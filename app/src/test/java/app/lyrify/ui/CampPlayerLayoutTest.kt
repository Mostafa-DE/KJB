package app.lyrify.ui

import android.icu.text.ListFormatter
import androidx.activity.ComponentActivity
import android.content.ComponentName
import android.os.Looper
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.text.LinkAnnotation
import coil3.BitmapImage
import coil3.DrawableImage
import coil3.gif.AnimatedImageDecoder
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.AsyncImagePainter
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import coil3.gif.animationEndCallback
import coil3.gif.repeatCount
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.captureToImage
import coil3.Extras
import coil3.compose.useExistingImageAsPlaceholder
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.transitionFactory
import coil3.transition.Transition
import coil3.request.SuccessResult
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampAsk
import app.lyrify.huddle.CampClock
import app.lyrify.huddle.CampCopy
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPlayer
import app.lyrify.huddle.CampSuggestAnswer
import app.lyrify.huddle.CampSuggestion
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.CancelAnswer
import app.lyrify.huddle.ClockSample
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CompletableDeferred
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.HuddleStorage
import app.lyrify.huddle.HuddleCrypto
import app.lyrify.huddle.HuddleServer
import app.lyrify.huddle.Kind
import app.lyrify.huddle.PostAnswer
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.Timeline
import org.junit.After
import org.robolectric.Shadows.shadowOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpRect
import app.lyrify.huddle.Invites
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.performScrollTo
import app.lyrify.huddle.FileSeal
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.SongFile
import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.library.albumKey
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.assertHasClickAction
import androidx.lifecycle.lifecycleScope
import app.lyrify.huddle.CampReaction
import app.lyrify.huddle.CampSong
import androidx.activity.enableEdgeToEdge
import android.graphics.Insets
import android.view.WindowInsets
import androidx.compose.ui.Alignment
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMoment
import app.lyrify.huddle.CampMove
import app.lyrify.huddle.CampDedication
import app.lyrify.huddle.HuddleState
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampKnock
import app.lyrify.huddle.CampBring
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SongFiles
import app.lyrify.library.LibraryGraph
import app.lyrify.library.SongRef
import app.lyrify.huddle.StepOut
import app.lyrify.player.AbPart
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.Transport
import app.lyrify.player.playerUi
import app.lyrify.settings.CampSettings
import app.lyrify.settings.DockTab
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.HuddlePhotos
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.swipeDown
import app.lyrify.huddle.CampMeet
import app.lyrify.huddle.CampSaid
import app.lyrify.huddle.MeetState

/**
 * The Camp's player as the owner's two-phone test on 4.2 r4 asked (fx5): the Campfire header is one compact bar (the
 * cover was a small tile under it and "Lyrics" broke into "Lyri / cs"), the player's chrome in a Camp takes no more
 * height than outside one so the cover keeps its size, the Lyrics chip stays on one line, the heart and Add to are back
 * for the host and a member (on the member's own copy, waiting while a song file still arrives), and a member is told
 * once that Camp songs come to their phone. Since fx10 (the owner's 4.2 r7) the Camp's player is the player's own layout:
 * its header in the top bar's slot, its row icons only, so the cover and everything under it sit where they do out of a
 * Camp; and the queue's handle is the dash alone. Made-up names only.
 */
internal abstract class CampPlayerFixtures {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    protected val toasts = ToastState()

    protected val names = listOf("Auk", "Ouzel", "Linnet", "Junco", "Tern", "Skua")

    /** The host's faces: you, then [guests] members. */
    protected fun faces(guests: Int) = listOf(CampFace("Wren", "s-wren", you = true, host = true, away = false)) +
        names.take(guests).map { CampFace(it, "f-$it", you = false, host = false, away = false) }

    protected val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)

    protected val friend = Friend("f-auk", "Auk", "o-auk", "i-auk", "ok", "ik", "j-auk", addedAt = 1, self = "s-auk", level = 2)

    protected val state = Message.CampState("s1", 0, "camp-1", 1, 1_000, 0, true, lantern, "h-lantern", members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk")))
    protected val hosting = CampView(CampPhase.HOSTING, "camp-1", null, "Wren", state, ownQueue = true)
    protected val member = CampView(CampPhase.LISTENING, "camp-1", "f-kit", "Kit", state)

    protected fun ui(path: String): PlayerUi {
        val book = QueueBook().play(listOf(SongRef(path)), 0, QueueSource(SourceKind.CAMP, "camp-1", "Kit"), now = 1).book
        return playerUi(book, Repeat.OFF, place = null, Transport(), library = null, now = 0)!!
    }

    protected val own = "/storage/emulated/0/Music/Made up/Paper Lantern.mp3"

    /** A Camp song saved from a temporary copy (fx14), in the kjb folder. */
    protected val saved = "/storage/emulated/0/Music/kjb/Kit Calloway - Paper Lantern.mp3"

    protected val songs = listOf(TITLE, NEXT, "Cedar Moss.mp3").map { SongRef("/storage/emulated/0/Music/Made up/$it") }

    protected var fontScale by mutableStateOf(1f)

    /**
     * Opus r1 P2-1 and the owner's 1B: in the real player of a Camp hosted here, a song Auk added shows Auk's face and its
     * bubble, and the cover (or the lyrics) is as tall and where it is with no adder; the Camp row stays on screen. At font
     * 1 and 1.5.
     */
    protected fun addedTakesNoHeight() {
        val activity = compose.activity
        inTheAppsCamp(listOf(friend)) {
            player()
            for (scale in listOf(1f, 1.5f)) {
                fontScale = scale
                val covers = listOf(null, "s-auk").map { by ->
                    camp(hosting.copy(state = state.copy(playing = false, by = by)))
                    assertEquals(if (by == null) 0 else 1, compose.onAllNodes(hasContentDescription(activity.getString(R.string.camp_added_by, "Auk"))).fetchSemanticsNodes().size)
                    compose.onNodeWithContentDescription(activity.getString(R.string.player_cover, TITLE)).getBoundsInRoot()
                }
                val at = "at font $scale: with no adder ${covers[0]}, with Auk ${covers[1]}"
                assertEquals(at, covers[0].top.value, covers[1].top.value, 0.5f)
                assertEquals(at, (covers[0].bottom - covers[0].top).value, (covers[1].bottom - covers[1].top).value, 0.5f)
                val queue = compose.onAllNodesWithContentDescription(activity.getString(R.string.player_queue)).fetchSemanticsNodes().single().boundsInRoot
                val foot = compose.onRoot().getBoundsInRoot().bottom
                assertTrue("at font $scale, the Camp row's Queue at $queue, the screen's foot at $foot", queue.bottom > queue.top && with(compose.density) { queue.bottom.toDp() } <= foot)
            }
        }
    }

    /** Auk's photo and yours, each one colour, so a face shows whose it is ([FriendFace]'s id). */
    protected val photos = mapOf("f-auk" to AUK_PHOTO, HuddlePhotos.OWN to OWN_PHOTO).mapValues { (_, color) ->
        NowCover(ByteArrayOutputStream().also { Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray())
    }

    /** Each pixel of the node tagged [tag] near [color], by its x. */
    protected fun shown(tag: String, color: Int): List<Int> = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().asAndroidBitmap().let { shot ->
        (0 until shot.width).flatMap { x -> (0 until shot.height).filter { y -> listOf(16, 8, 0).all { abs((color shr it and 0xFF) - (shot.getPixel(x, y) shr it and 0xFF)) <= 12 } }.map { x } }
    }

    /**
     * 4.5 (the owner's mockup, design 5.1): in the real player of a Camp hosted here, the react button ends the title row,
     * at the player's right edge 24 dp in, beside the title and in its row; the title keeps the middle. At font 1 and 2.
     */
    protected fun reactInTheTitleRow() {
        player()
        camp(hosting)
        val activity = compose.activity
        val width = compose.onRoot().getBoundsInRoot().right
        for (scale in listOf(1f, 2f)) {
            fontScale = scale
            compose.waitForIdle()
            val react = compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).getBoundsInRoot()
            val title = compose.onNodeWithText(TITLE).getBoundsInRoot()
            val at = "at font $scale, the react button at $react, the title at $title"
            assertEquals(at, (width - 24.dp).value, react.right.value, 1f)
            assertEquals(at, width.value / 2, ((title.left + title.right) / 2).value, 1f)
            assertTrue(at, react.left >= title.right - 0.5.dp)
            assertTrue(at, (react.top + react.bottom) / 2 in title.top..title.bottom)
        }
    }

    /**
     * 4.5 (design 5.1): in the real player of a Camp hosted here, the picker, its first row alone and all three rows, opens
     * from the title row's foot over the artist, the seek bar and the controls, never over the cover and never past the
     * Camp row's foot; whatever does not fit scrolls inside it, each emoji whole once scrolled to. The react button stays
     * where it is. A tap where Play is closes it and plays nothing; so does Back. At font 1 and 2, on a phone with
     * [navigation] and [gestures] at its foot when given.
     */
    protected fun pickerFromTheTitleRow(navigation: Dp? = null, gestures: Dp = 0.dp) {
        navigation?.let { bottomInsets(it, gestures) }
        player()
        camp(hosting)
        val activity = compose.activity
        val density = compose.density
        fun bounds(words: String) = compose.onNodeWithContentDescription(words).getBoundsInRoot()
        for (scale in listOf(1f, 2f)) {
            fontScale = scale
            compose.waitForIdle()
            val react = bounds(activity.getString(R.string.camp_react))
            val title = compose.onNodeWithText(TITLE).getBoundsInRoot()
            val cover = bounds(activity.getString(R.string.player_cover, TITLE))
            // The Camp row's foot: the queue's handle starts there; the screen's foot where a large font pushes it off.
            val handle = bounds(activity.getString(R.string.player_next_open, NEXT))
            val foot = if (handle.bottom > handle.top) handle.top else compose.onRoot().getBoundsInRoot().bottom
            val play = bounds(activity.getString(R.string.player_play))
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).performClick()
            for (more in listOf(false, true)) {
                if (more) compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_more)).performClick()
                compose.waitForIdle()
                val picker = compose.onNodeWithTag(CAMP_PICKER_TAG).getBoundsInRoot()
                val at = "at font $scale with ${if (more) "three rows" else "one row"}, the picker at $picker"
                // 8 dp under the title row (the mockup), so it never covers the close button, which reaches past the row.
                assertEquals("$at, the title at $title", (title.bottom + 8.dp).value, picker.top.value, 1f)
                assertTrue("$at, the cover at $cover", picker.top >= cover.bottom - 0.5.dp)
                assertTrue("$at, the Camp row's foot at $foot", picker.bottom <= foot + 0.5.dp)
                assertEquals(at, react, bounds(activity.getString(R.string.camp_react_close)))
                val cells = (if (more) REACTION_WORDS + R.string.camp_react_fewer else REACTION_WORDS.take(6) + R.string.camp_react_more).map { activity.getString(it) }
                cells.forEach { words ->
                    compose.onNodeWithContentDescription(words).performScrollTo()
                    val cell = bounds(words)
                    assertTrue("$at, $words at $cell", cell.left >= picker.left - 0.5.dp && cell.right <= picker.right + 0.5.dp && cell.top >= picker.top - 0.5.dp && cell.bottom <= picker.bottom + 0.5.dp)
                    assertTrue("$at, $words at $cell", cell.bottom - cell.top >= 48.dp - 0.5.dp)
                }
            }
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_fewer)).performClick()
            compose.waitForIdle()
            // Play where the picker, its phrase row too, leaves it clear; else the cover, which a tap would turn to the lyrics.
            val tap = if (play.top >= compose.onNodeWithTag(CAMP_PICKER_TAG).getBoundsInRoot().bottom) play else cover
            compose.onRoot().performTouchInput { click(with(density) { Offset(((tap.left + tap.right) / 2).toPx(), ((tap.top + tap.bottom) / 2).toPx()) }) }
            compose.waitForIdle()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
            compose.onNodeWithContentDescription(activity.getString(R.string.player_play)).assertExists()
            compose.onNodeWithContentDescription(activity.getString(R.string.player_cover, TITLE)).assertExists()
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).performClick()
            compose.waitForIdle()
            compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
        }
    }

    /**
     * The real player, out of a Camp and in the one hosted here, with the same song: the cover's size and place, the
     * title's, the progress bar's, Play's and the second row's heart are the same within 1 dp (the owner's 4.2 r7: in a
     * Camp the cover was wider and everything under it sat elsewhere), at font 1 and 1.5. End still asks first.
     */
    protected fun sameInACampAndOut() {
        player()
        val activity = compose.activity
        for (scale in listOf(1f, 1.5f)) {
            fontScale = scale
            val places = listOf(CampView(), hosting).map { view ->
                camp(view)
                listOf(
                    compose.onNodeWithContentDescription(activity.getString(R.string.player_cover, TITLE)),
                    compose.onNodeWithText(TITLE),
                    compose.onNodeWithContentDescription(activity.getString(R.string.player_position)),
                    compose.onNodeWithContentDescription(activity.getString(R.string.player_play)),
                    compose.onNodeWithContentDescription(activity.getString(R.string.lib_favourite_song)),
                ).map { it.getBoundsInRoot() }
            }
            places[0].zip(places[1]).forEachIndexed { at, (out, inCamp) ->
                // The title keeps its line and its middle; in a Camp the react button ends its row (4.5, design 5.1).
                val across = if (PARTS[at] == "the title") Triple("middle", (out.left + out.right) / 2, (inCamp.left + inCamp.right) / 2) else Triple("left", out.left, inCamp.left)
                val wide = Triple("width", out.right - out.left, inCamp.right - inCamp.left).takeIf { PARTS[at] != "the title" }
                for ((side, a, b) in listOfNotNull(Triple("top", out.top, inCamp.top), across, wide, Triple("height", out.bottom - out.top, inCamp.bottom - inCamp.top))) {
                    assertEquals("${PARTS[at]}'s $side at font $scale: out of a Camp $a, in one $b", a.value, b.value, 1f)
                }
            }
        }
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_end)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(activity.getString(R.string.camp_end_camp)).assertExists()
    }

    /** The real player with [played] playing from the first, at [fontScale]. */
    protected fun player(played: List<SongRef> = songs, nav: Navigator = Navigator(NavState.start(DockTab.LIBRARY))) {
        val core = PlayerGraph.core(compose.activity)
        // The queues are read off the main thread, and handed back through the main looper (QueueUndoTest).
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        compose.runOnUiThread { core.change { QueueBook().play(played, 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book } }
        compose.setContent { Shell(fontScale, nav) { key(fontScale) { PlayerView(Settings()) } } }
        compose.waitForIdle()
    }

    /**
     * Sent to you's cards played with this phone in [view]'s Camp: Kit's card of two songs here and one of a song
     * not here, which [check]'s note says. [check] plays them ([play]) over the Camp's sheets; the Camp ends after.
     */
    protected fun cardsPlayed(view: CampView, check: (play: () -> Unit, note: String) -> Unit) {
        val activity = compose.activity
        // A play asks the session's controller: here the service binds to nothing (ReorderHandleTest).
        shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        val cards = listOf(
            ReadCard("c1", "f-kit", opened = false, songs = listOf(song("Music/Made up/$TITLE"), song("Music/Made up/$NEXT"))),
            ReadCard("c2", "f-kit", opened = false, songs = emptyList(), missing = listOf(lantern)),
        )
        try {
            camp(view)
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            val play = { compose.runOnIdle { playCards(activity, activity.lifecycleScope, toasts, activity.resources, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) } }
            check(play, activity.resources.getQuantityString(R.plurals.huddle_cards_skipped, 1, 1))
        } finally {
            camp(CampView())
        }
    }

    protected fun sheetShows() = compose.waitUntil(10_000) { compose.onAllNodes(hasText(compose.activity.getString(R.string.camp_just_me))).fetchSemanticsNodes().isNotEmpty() }

    /** [note] shows and New's write lands, each once: after a settle, no second of either. */
    protected fun saidAndOpenedOnce(note: String, written: Int) {
        val huddle = HuddleGraph.huddle(compose.activity)
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            toasts.current?.toast?.text == note && huddle.cardsWritten.value == written + 1
        }
        val shown = toasts.current
        compose.mainClock.advanceTimeBy(2_000)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        assertSame("one toast", shown, toasts.current)
        assertEquals("one opened write", written + 1, huddle.cardsWritten.value)
    }

    /** The app's Camp as this phone sees it, set as its own changes set it: the Camp lives on past the test, so it ends out of one. */
    protected fun camp(view: CampView) {
        HuddleGraph.camp(compose.activity).putView(view)
        compose.waitForIdle()
    }

    /** A phone with Android's [navigation] bar and [gestures] area at its foot, drawn edge to edge as KJB is. */
    protected fun bottomInsets(navigation: Dp, gestures: Dp) = compose.runOnUiThread {
        compose.activity.enableEdgeToEdge()
        val decor = compose.activity.window.decorView
        fun px(dp: Dp) = (dp.value * compose.activity.resources.displayMetrics.density).toInt()
        decor.setOnApplyWindowInsetsListener { view, insets ->
            view.onApplyWindowInsets(
                WindowInsets.Builder(insets)
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, px(navigation)))
                    .setInsets(WindowInsets.Type.mandatorySystemGestures(), Insets.of(0, 0, 0, px(gestures)))
                    .build(),
            )
        }
        decor.requestApplyInsets()
    }

    /** The app's song files' streams on a full disk, as its fetches set them: the files live on past the test, so it ends with none. */
    protected fun streaming(streams: Map<String, String>) {
        HuddleGraph.files(compose.activity).putStreaming(streams)
        compose.waitForIdle()
    }

    /**
     * A temporary copy of the song of [hash] downloading as [fileId] (fx14), in the app's song files' book as a fetch puts
     * it there; its host is no server of the app's, so nothing downloads and the test moves it on with [incoming].
     */
    protected fun temporary(fileId: String, hash: String) {
        val file = SongFile(hash, "mp3", fileId, "huddle.example", 4_000_000, parts = 1, expiresAt = Long.MAX_VALUE, key = "key", token = "token")
        book(listOf(IncomingFile(fileId, null, lantern, file, FileStage.WAITING, at = System.currentTimeMillis(), temporary = true)))
    }

    /**
     * The app's song files' book holding [incoming], written as its changes write it: the files live on past the test, so
     * it ends with none. The app's own start of its song files, once as they are made, drops a Camp's temporary copies: set
     * again till it ran.
     */
    protected fun book(incoming: List<IncomingFile>) {
        val files = HuddleGraph.files(compose.activity)
        Thread.sleep(BOOK_SETTLE_MS)
        repeat(BOOK_TRIES) {
            runBlocking { files.putIncoming(incoming) }
            // Twice, apart: the start may come in between.
            repeat(2) {
                Thread.sleep(BOOK_SETTLE_MS)
                compose.waitForIdle()
            }
            if (files.incoming.value.keys == incoming.mapTo(HashSet()) { it.fileId }) return
        }
        error("the book was not set")
    }

    /** The app's song files received, as its downloads set them: the files live on past the test, so it ends with none. */
    protected fun incoming(files: Map<String, IncomingFile>) {
        runBlocking { HuddleGraph.files(compose.activity).putIncoming(files.values.toList()) }
        compose.waitForIdle()
    }

    @After
    fun outOfTheCamp() {
        camp(CampView())
        streaming(emptyMap())
        book(emptyList())
    }

    /**
     * The Camp's reactions as the player lays them out (PlayerScreen.kt) on a phone 48 dp wider than the [side] dp [cover]:
     * the react button ending the row under it (4.5), the picker it opens hanging from that row over 220 dp of the details.
     */
    @Composable
    protected fun CoverAndPicker(side: Dp, cover: @Composable () -> Unit = {}) {
        var open by rememberSaveable { mutableStateOf(false) }
        Box(Modifier.width(side + 48.dp)) {
            Column(Modifier.padding(horizontal = 24.dp)) {
                Box(Modifier.size(side).testTag(CAMP)) {
                    cover()
                    CampReactions(hosting, Modifier.matchParentSize(), thump = null)
                }
                Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.CenterEnd) { CampReactButton(hosting, open) { open = it } }
                Spacer(Modifier.height(220.dp))
            }
            with(LocalDensity.current) { CampPickerLayer(hosting, social = false, open, { open = it }, (side + 48.dp).roundToPx(), (side + 268.dp).roundToPx()) }
        }
    }

    protected fun queuePane() = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, compose.activity.getString(R.string.queue_title)))

    /**
     * [test] in the app's Camp with its social side at hand: this phone is Wren (s-wren) with [friends], and the server's
     * clock is known, so a cue, a reaction or an End goes as on a phone; [test] hears each moment the Camp says. What
     * Huddle sends lands in [sent], never on the network: a friend's message goes once their key is readable; made-up
     * keys seal nothing, as before; the server's [answer] to each. Wren's Huddle, its server, the clock and the Camp's own social state (a drink, the cues'
     * limits) are as before after it.
     */
    protected fun inTheAppsCamp(friends: List<Friend> = emptyList(), answer: PostAnswer = PostAnswer.POSTED, test: (moments: List<CampMoment>) -> Unit) {
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val huddle = HuddleGraph.huddle(activity)
        val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(huddle) as HuddleStorage
        val server = Huddle::class.java.getDeclaredField("server").apply { isAccessible = true }
        val real = server.get(huddle) as HuddleServer
        val before = runBlocking { storage.state.first() }
        val clock = Camp::class.java.getDeclaredField("clock").apply { isAccessible = true }.get(camp) as CampClock
        val moments = CopyOnWriteArrayList<CampMoment>()
        val heard = CoroutineScope(Dispatchers.Unconfined).launch { camp.moments.collect { moments += it } }
        try {
            server.set(
                huddle,
                object : HuddleServer by real {
                    override suspend fun send(box: String, kind: Kind, data: String, wake: String?): PostAnswer {
                        sent += box to data
                        return answer
                    }

                    // A friend request's slot (F2) is made (once [creating]) and taken back here, never on the network.
                    override suspend fun createInvite(invite: String, owner: String): Boolean {
                        creating.await()
                        return true
                    }

                    override suspend fun cancelInvite(owner: String): CancelAnswer = CancelAnswer.Gone
                },
            )
            runBlocking { withTimeout(30.seconds) { assertTrue(storage.change { it.copy(name = "Wren", self = "s-wren", friends = friends) }) } }
            val sent = SystemClock.elapsedRealtimeNanos()
            assertTrue(clock.add(ClockSample(sent, System.currentTimeMillis().toDouble(), sent + 1_000_000)))
            compose.waitForIdle()
            test(moments)
        } finally {
            creating.complete(Unit)
            heard.cancel()
            camp.attach(null)
            // Bounded: a write stuck on the main looper fails the test instead of holding the shared Gradle lock.
            runBlocking { withTimeout(30.seconds) { storage.change { before } } }
            server.set(huddle, real)
            clock.clear()
            Camp::class.java.getDeclaredMethod("reset").apply { isAccessible = true }.invoke(camp)
        }
    }

    /** [moment] said by the app's Camp, as one a friend's state or cue brings. */
    protected fun said(moment: CampMoment) {
        @Suppress("UNCHECKED_CAST")
        val moments = Camp::class.java.getDeclaredField("_moments").apply { isAccessible = true }.get(HuddleGraph.camp(compose.activity)) as MutableSharedFlow<CampMoment>
        assertTrue(moments.tryEmit(moment))
    }

    /** Huddle's sends in [inTheAppsCamp]: each mailbox and the sealed message put in it. */
    protected val sent = CopyOnWriteArrayList<Pair<String, String>>()

    /** Made in [inTheAppsCamp]: a friend request's slot waits for this, the server's answer. */
    protected var creating = CompletableDeferred(Unit)

    /** What the app's Camp sent [friend] in [inTheAppsCamp], opened with their key. */
    protected fun sentTo(friend: Friend): List<Message> = sent.filter { it.first == friend.outBox }.mapNotNull { (box, data) ->
        HuddleCrypto.open(HuddleCrypto.decode(friend.outKey)!!, HuddleCrypto.decode(data)!!, box.encodeToByteArray())?.let(Messages::decode)
    }

    /** A player that only notes what the app's Camp asks of it: the host's controls and the songs it plays next. */
    protected class NotedPlayer : CampPlayer {
        val controls = CopyOnWriteArrayList<CampAction>()
        val next = CopyOnWriteArrayList<SongRef>()

        override suspend fun playing(): CampNow? = null

        override suspend fun copy(song: CardSong, hash: String): CampCopy? = null

        override suspend fun campSong(song: SongRef): CampSong = CampSong(CardSong(song.path.substringAfterLast('/'), null, null, 200_000), "h-${song.path.substringAfterLast('/')}")

        override fun control(action: CampAction, positionMs: Long?) {
            controls += action
        }

        override fun playNext(songs: List<SongRef>, play: Boolean) {
            next += songs
        }

        override fun endWith(songs: List<SongRef>) = Unit

        override fun keep(campId: String, hostName: String, songs: List<SongRef>) = Unit

        override fun waitingMove(): Pair<Long, Long?>? = null

        override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit

        override fun pick(hash: String, nth: Int) = Unit

        override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()
    }

    @Composable
    protected fun Shell(fontScale: Float, nav: Navigator = remember { Navigator(NavState.start(DockTab.LIBRARY)) }, content: @Composable () -> Unit) {
        val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides toasts, LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            // The shell's double taps, whose favourite a Camp's Save hands its love to (fx14).
            CompositionLocalProvider(LocalDoubleTaps provides rememberDoubleTaps()) {
                LyrifyTheme(content = content)
            }
        }
    }

    protected companion object {
        const val BAND = "band"
        const val CHIP = "chip"
        const val COVER = "cover"
        val AUK_PHOTO = 0xFF22AA44.toInt()
        val OWN_PHOTO = 0xFF2244CC.toInt()
        // A 24 dp face at xxhdpi is 72 px across: well over a few stray pixels.
        const val FACE_PX = 1_000
        const val CAMP = "camp"
        const val NORMAL = "normal"
        // A file the library does not know is named by its file's name (shownTitle).
        const val TITLE = "Amber Lantern.mp3"
        const val NEXT = "Birch Harbour.mp3"
        const val LONG = "The Saltmarsh Choir Sings Harbour Bells Under a Copper Moon.mp3"
        // A Camp's id as KJB makes them, 22 base64url characters: a message that names another reads as none.
        const val CAMP_ID = "Camp-made-up-for-tests"
        val PARTS = listOf("the cover", "the title", "the progress bar", "Play", "the heart")
        const val BOOK_TRIES = 5
        const val BOOK_SETTLE_MS = 200L
        const val MARQUEE_TITLE = "A Made-up Song Whose Title Runs On and On Past Two Lines Easily Here"
        const val MARQUEE_ARTIST = "The Made-up Orchestra of Very Long Names"
        const val ARABIC_TITLE = "أغنية من تأليفنا عن أجراس الميناء تحت قمر نحاسي في ليلة صيفية طويلة"
        const val ARABIC_ARTIST = "فرقة الأسماء الطويلة جدا من المدينة القديمة على شاطئ البحر"

        /** The furthest [drift] looks, in px: 0.6 s at 30 dp a second is 54 px at xxhdpi. */
        const val DRIFT_REACH = 90
    }
}

/** The Camp's bar, faces and sheets; joining, invites and friend requests. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
internal class CampPlayerLayoutTest : CampPlayerFixtures() {
    @Test
    fun theCampHeaderIsOneBarOfAtMost64DpWithOneOrSixGuestsAtFontOneAndOneAndAHalf() {
        var shown by mutableStateOf(1f to 1)
        compose.setContent {
            val (scale, guests) = shown
            Shell(scale) {
                key(shown) {
                    Box(Modifier.width(360.dp).testTag(BAND)) {
                        CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(guests + 1), compose.activity.getString(R.string.camp_control_you), "", faces(guests), onClose = {}, onSettings = {}, onMembers = {})
                    }
                }
            }
        }
        for (scale in listOf(1f, 1.5f)) {
            for (guests in listOf(1, 6)) {
                shown = scale to guests
                compose.waitForIdle()
                val band = compose.onNodeWithTag(BAND).getBoundsInRoot()
                // On 4.2 r4 the band was some 160 dp: who controls, the pill and a row of 40 dp faces with their names.
                assertTrue("the header at font $scale with $guests guests is ${band.bottom - band.top}", band.bottom - band.top <= 64.dp)
            }
        }
        // Six guests: four faces and "+2"; TalkBack hears every name.
        val stack = compose.onNodeWithTag(CAMP_FACES_TAG).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
        for (name in names) assertTrue("$name in \"$stack\"", name in stack)
    }

    @Test
    fun theFacesGiveWayBeforeTheTitleOrThePillIsCut() {
        // The lead on r4: at 360 dp, font 1.5, six guests showed "Your C..." and "Live · 7 in ..." beside four faces and +2.
        compose.setContent {
            Shell(1.5f) {
                Box(Modifier.width(360.dp)) {
                    CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(7), compose.activity.getString(R.string.camp_control_you), "", faces(6), onClose = {}, onSettings = {}, onMembers = {})
                }
            }
        }
        for (words in listOf(compose.activity.getString(R.string.camp_yours), compose.activity.getString(R.string.camp_sync_live, 7))) {
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            assertFalse("\"$words\" is cut", results.single().isLineEllipsized(0))
        }
        // The faces are still there, fewer, with TalkBack naming all six.
        val stack = compose.onNodeWithTag(CAMP_FACES_TAG).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
        for (name in names) assertTrue("$name in \"$stack\"", name in stack)
    }

    @Test
    fun theCampBarShowsWhoCanChangeSongsWholeOrNotAtAll() {
        // The lead on r3: "Only you can c..." cut mid-word reads worse than no phrase; TalkBack and Camp settings keep it.
        var shown by mutableStateOf(360.dp to 6)
        var full = 0f
        compose.setContent {
            Shell(1f) {
                val who = compose.activity.getString(R.string.camp_control_you)
                full = rememberTextMeasurer().measure(who, MaterialTheme.typography.bodySmall).size.width.toFloat()
                val (width, guests) = shown
                key(shown) {
                    Box(Modifier.width(width)) {
                        CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(guests + 1, "Auk".takeIf { guests == 1 }), who, "", faces(guests), onClose = {}, onSettings = {}, onMembers = {})
                    }
                }
            }
        }
        for (each in listOf(360.dp to 6, 360.dp to 1, 600.dp to 1)) {
            shown = each
            compose.waitForIdle()
            val words = compose.onAllNodesWithTag(CAMP_WHO_TAG, useUnmergedTree = true).fetchSemanticsNodes()
            for (node in words) assertEquals("the phrase at $each is whole", full, node.size.width.toFloat(), 1f)
            if (each.first == 600.dp) assertEquals("room for it at 600 dp", 1, words.size)
        }
        // TalkBack hears it whichever way.
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.camp_control_you), substring = true).assertExists()
    }

    @Test
    fun theFacesOpenWhoIsInTheCampByATapOrTalkBackAnd48DpToTouch() {
        // The owner's 4.3 ask (cm1): the faces were only a sign, with nothing to open.
        var opened = 0
        compose.setContent {
            Shell(1f) {
                Box(Modifier.width(360.dp)) {
                    CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(2, "Auk"), compose.activity.getString(R.string.camp_control_you), "", faces(1), onClose = {}, onSettings = {}, onMembers = { opened++ })
                }
            }
        }
        val faces = compose.onNodeWithTag(CAMP_FACES_TAG)
        val node = faces.fetchSemanticsNode()
        assertEquals(Role.Button, node.config.getOrNull(SemanticsProperties.Role))
        assertEquals(compose.activity.getString(R.string.camp_members_see), node.config.getOrNull(SemanticsActions.OnClick)?.label)
        // TalkBack still hears the names.
        assertTrue("Auk" in node.config[SemanticsProperties.ContentDescription].joinToString())
        // One 28 dp face, still 48 dp to touch both ways.
        val density = compose.activity.resources.displayMetrics.density
        val touch = node.touchBoundsInRoot
        assertTrue("the faces are ${touch.width / density} by ${touch.height / density} dp to touch", touch.width >= 48 * density - 0.5f && touch.height >= 48 * density - 0.5f)
        faces.performClick()
        faces.performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(2, opened)
        // Just under the drawn faces, inside the 48 dp to touch, a tap opens it too (Grok review: the row is clipped round).
        val shown = faces.getBoundsInRoot()
        compose.onRoot().performTouchInput { click(Offset(((shown.left + shown.right) / 2).toPx(), (shown.bottom + 6.dp).toPx())) }
        compose.waitForIdle()
        assertEquals(3, opened)
    }

    @Test
    fun whoIsInTheCampListsEveryoneTheHostFirstEachWithWhereTheyAreInPlainWords() {
        val people = listOf(
            CampFace("Kit", "f-kit", you = false, host = true, away = false),
            CampFace("Auk", "f-auk", you = false, host = false, away = true),
            CampFace("Wren", "s-wren", you = true, host = false, away = false),
            CampFace("Moss", "s-moss", you = false, host = false, away = false),
            CampFace("Linnet", "s-linnet", you = false, host = false, away = false, getting = true),
        )
        compose.setContent { Shell(1f) { CampMembersSheet(people, getting = true, onDismiss = {}) } }
        val activity = compose.activity
        compose.onNodeWithText(activity.getString(R.string.camp_members)).assertExists()
        val host = activity.getString(R.string.camp_host)
        val you = activity.getString(R.string.camp_you)
        val listening = activity.getString(R.string.camp_listening)
        // Getting the song: yours as this phone knows it, a member's as the host lists them.
        val getting = activity.getString(R.string.camp_getting_song)
        val rows = listOf("Kit" to "$host · $listening", "Auk" to activity.getString(R.string.camp_away), "Wren" to "$you · $getting", "Moss" to listening, "Linnet" to getting)
        val tops = rows.map { (name, line) ->
            compose.onNodeWithText(line, useUnmergedTree = true).assertExists()
            // Each row is one thing to TalkBack: the name, then where they are.
            val row = compose.onNode(hasText(name) and hasText(line))
            row.assertExists()
            row.getBoundsInRoot().top
        }
        assertEquals("the host first, then the members in the Camp's order", tops.sorted(), tops)
    }

    @Test
    fun theHostsListSaysAMemberOnAKjbBefore45NeedsAnUpdateForHeartsAndPhrases() {
        val people = listOf(
            CampFace("Wren", "s-wren", you = true, host = true, away = false),
            CampFace("Auk", "f-auk", you = false, host = false, away = false, oldSocial = true),
            CampFace("Kit", "f-kit", you = false, host = false, away = false),
        )
        compose.setContent { Shell(1f) { CampMembersSheet(people, getting = false, onDismiss = {}) } }
        val activity = compose.activity
        val listening = activity.getString(R.string.camp_listening)
        val update = activity.getString(R.string.camp_member_old_social)
        assertEquals("their KJB shows every reaction but the hearts and phrases", "Needs a KJB update for hearts and phrases", update)
        compose.onNode(hasText("Auk") and hasText("$listening · $update")).assertExists()
        compose.onNode(hasText("Kit") and hasText(listening)).assertExists()
        assertEquals(1, compose.onAllNodesWithText(update, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun aMembersPickerSaysItsHostOnAKjbBefore45NeedsAnUpdateForHeartsAndPhrasesTillTheHostUpdates() {
        val activity = compose.activity
        val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleStorage
        val before = runBlocking { storage.state.first() }
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL - 1)
        val line = activity.getString(R.string.camp_host_old_social, "Kit")
        assertEquals("Kit needs a KJB update for hearts and phrases", line)
        fun host(friend: Friend) {
            runBlocking { assertTrue(storage.change { it.copy(friends = listOf(friend)) }) }
            compose.waitForIdle()
        }
        try {
            host(kit)
            player()
            camp(member)
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).performClick()
            compose.onNodeWithText(line).assertExists()
            compose.onNodeWithText(activity.getString(R.string.camp_celebrate)).assertDoesNotExist()
            // The host updates mid-Camp: the player's own campSocial turns the hearts and phrases on.
            host(kit.copy(level = Messages.SOCIAL_LEVEL))
            compose.onNodeWithText(line).assertDoesNotExist()
            compose.onNodeWithText(activity.getString(R.string.camp_celebrate)).assertExists()
        } finally {
            runBlocking { storage.change { before } }
        }
    }

    @Test
    fun whoIsInTheCampOpensOnTheHostsPhoneAndAMembersFromTheAppsCamp() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Moss", CampMemberState.STEPPED_OUT, "s-moss"))
        val activity = compose.activity
        camp(hosting.copy(state = state.copy(members = members)))
        compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.Members) {} } }
        compose.waitForIdle()
        compose.onNodeWithText(activity.getString(R.string.camp_members)).assertExists()
        compose.onNode(hasText("Auk") and hasText(activity.getString(R.string.camp_listening))).assertExists()
        compose.onNode(hasText("Moss") and hasText(activity.getString(R.string.camp_away))).assertExists()
        // You host: your row says so.
        compose.onNodeWithText("${activity.getString(R.string.camp_host)} · ${activity.getString(R.string.camp_you)} · ${activity.getString(R.string.camp_listening)}", useUnmergedTree = true).assertExists()
        // A member's phone: Kit hosts; waiting for Kit is no Away (tl3), its own Pause or music is.
        camp(member.copy(state = state.copy(members = members), waiting = true))
        compose.onNode(hasText("Kit") and hasText("${activity.getString(R.string.camp_host)} · ${activity.getString(R.string.camp_away)}")).assertDoesNotExist()
        camp(member.copy(state = state.copy(members = members), hostAway = true))
        compose.onNode(hasText("Kit") and hasText("${activity.getString(R.string.camp_host)} · ${activity.getString(R.string.camp_away)}")).assertExists()
        compose.onNode(hasText("Auk") and hasText(activity.getString(R.string.camp_listening))).assertExists()
    }

    @Test
    fun theCampsHeaderAndRowTakeNoMoreHeightThanThePlayersTopBarAndSecondRowSoTheCoverKeepsItsSize() {
        val ui = ui(own)
        val connection = PlayerGraph.connection(compose.activity)
        compose.setContent {
            Shell(1f) {
                // The player's content is 312 dp wide on a 360 dp phone (24 dp each side).
                Column(Modifier.width(312.dp)) {
                    Column(Modifier.testTag(CAMP)) {
                        CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(7), compose.activity.getString(R.string.camp_control_you), "", faces(6), onClose = {}, onSettings = {}, onMembers = {})
                        CampRow(hosting, ui, onQueue = {}, onLibrary = {}, onMore = {}, onEnd = {})
                    }
                    Box(Modifier.testTag(NORMAL)) { SecondaryRow(ui, connection, onQueue = {}, onLibrary = {}) }
                }
            }
        }
        val camp = compose.onNodeWithTag(CAMP).getBoundsInRoot().let { it.bottom - it.top }
        val normal = compose.onNodeWithTag(NORMAL).getBoundsInRoot().let { it.bottom - it.top } + PLAYER_BAR
        // On 4.2 r4 the Camp's took 88 dp more. At font 1.5 the row's words take two lines; the Camp leaves out the
        // Suggested line instead (PlayerScreen.kt), and the renders measure the covers.
        assertTrue("the Camp's chrome is $camp, the player's $normal", camp <= normal + 0.5.dp)
    }

    @Test
    fun theLyricsChipStaysOnOneLineOnASmallCoverAtALargeFont() {
        compose.setContent {
            Shell(1.5f) {
                Box(Modifier.size(100.dp)) { CoverFace(ui(own), 100.dp, 100.dp, enabled = true, onFlip = {}, onNext = {}, onPrevious = {}) }
            }
        }
        val words = compose.activity.getString(R.string.player_lyrics_chip)
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        // On 4.2 r4 it broke into "Lyri / cs" over the Camp's small cover.
        assertEquals(1, results.single().lineCount)
        // Laid out whole: as wide as the word, nothing cut (the chip may reach past a cover too small for it).
        val laid = results.single()
        assertFalse(laid.isLineEllipsized(0))
        assertEquals(laid.multiParagraph.intrinsics.maxIntrinsicWidth, laid.size.width.toFloat(), 1f)
        // 48 dp to touch (Grok review of fx5).
        val chip = compose.onNodeWithContentDescription(compose.activity.getString(R.string.player_show_lyrics)).fetchSemanticsNode().touchBoundsInRoot
        assertTrue("the chip is ${chip.height} px tall to touch", chip.height >= 48 * compose.activity.resources.displayMetrics.density - 0.5f)
    }

    @Test
    fun theHostsCampRowIsEndQueueHeartAddASongAndMoreWithEndFirstAwayFromNextAndSkip() {
        var more: SongRef? = null
        var ended = 0
        compose.setContent { Shell(1f) { Box(Modifier.width(312.dp)) { CampRow(hosting, ui(own), onQueue = {}, onLibrary = {}, onMore = { more = it }, onEnd = { ended++ }) } } }
        val activity = compose.activity
        // fx5 (items 5, 6): no "Camp" (the header's gear opens Camp settings); End first, on the side away from Next and skip.
        val order = listOf(activity.getString(R.string.camp_end), activity.getString(R.string.player_queue), activity.getString(R.string.lib_favourite_song), activity.getString(R.string.camp_add_song), activity.getString(R.string.player_more))
        val lefts = order.map { words -> compose.onNode(hasText(words) or hasContentDescription(words)).getBoundsInRoot().left }
        assertEquals(lefts.sorted(), lefts)
        compose.onNodeWithContentDescription(activity.getString(R.string.lib_favourite_song)).performClick()
        compose.waitUntil(10_000) { runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == own } }
        compose.onNodeWithContentDescription(activity.getString(R.string.player_more)).performClick()
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_end)).performClick()
        compose.runOnIdle {
            assertEquals(own, more?.path)
            assertEquals(1, ended)
        }
    }

    @Test
    fun aMembersHeartAndMoreActOnTheirOwnCopyAndWaitWhileTheSongFileStillArrivesAndLeaveNeedsNoConfirm() {
        var more: SongRef? = null
        var playing by mutableStateOf(own)
        compose.setContent { Shell(1f) { CampRow(member, ui(playing), onQueue = {}, onLibrary = {}, onMore = { more = it }, onEnd = { error("a member has no End") }) } }
        val activity = compose.activity
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_leave)).assertExists()
        // Their own copy: as the host's.
        compose.onNodeWithContentDescription(activity.getString(R.string.player_more)).performClick()
        compose.runOnIdle { assertEquals(own, more?.path) }
        // The host's copy still arriving: both wait, and say why, TalkBack too.
        more = null
        playing = "${SongFiles.SCHEME}://file-9"
        compose.waitForIdle()
        val wait = activity.getString(R.string.camp_wait_download)
        assertEquals("the heart and More", 2, compose.onAllNodes(hasContentDescription(wait) and hasClickAction()).fetchSemanticsNodes().size)
        compose.onAllNodes(hasContentDescription(wait)).onFirst().performClick()
        compose.waitUntil(5_000) { toasts.current?.toast?.text == wait }
        compose.onAllNodes(hasContentDescription(wait))[1].performClick()
        compose.runOnIdle { assertNull(more) }
        assertFalse(runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == playing })
        // Leave asks nothing first: one tap leaves, and says so.
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_leave)).performClick()
        compose.waitUntil(5_000) {
            // Leave runs on the activity's scope, handed back through the main looper (as player() waits).
            shadowOf(Looper.getMainLooper()).idle()
            toasts.current?.toast?.text == activity.getString(R.string.camp_left)
        }
    }

    @Test
    fun aMembersHeartAndMoreSayASongThatOnlyStreamsOnAPhoneAlmostFullIsNotSaved() {
        // fx12: a full disk's Camp song only streams (SongFiles.streaming); they said it was still downloading.
        var more: SongRef? = null
        streaming(mapOf("file-9" to "h-lantern"))
        val playing = "${SongFiles.SCHEME}://file-9"
        compose.setContent { Shell(1f) { CampRow(member, ui(playing), onQueue = {}, onLibrary = {}, onMore = { more = it }, onEnd = { error("a member has no End") }) } }
        val activity = compose.activity
        val notSaved = activity.getString(R.string.camp_not_saved_room)
        assertEquals("the heart and More", 2, compose.onAllNodes(hasContentDescription(notSaved) and hasClickAction()).fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_wait_download)).assertDoesNotExist()
        compose.onAllNodes(hasContentDescription(notSaved)).onFirst().performClick()
        compose.waitUntil(5_000) { toasts.current?.toast?.text == notSaved }
        compose.onAllNodes(hasContentDescription(notSaved))[1].performClick()
        compose.runOnIdle { assertNull(more) }
        assertFalse(runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == playing })
    }

    @Test
    fun everyCampReasonFitsTheOneLineToastWholeAt360DpAndFont15() {
        // fx12 (the lead): the heart's reason was cut ("...It isn't sa..."). Measured with the toast's own text style; the
        // room is a 360 dp screen less the narrowest toast slot's sides (ScreenPadding) and the pill's 8 dp, 24 dp icon,
        // 8 dp gap and 16 dp end (Chrome.kt ToastPill).
        val reasons = listOf(R.string.camp_wait_download, R.string.camp_not_saved_room, R.string.huddle_file_failed, R.string.huddle_file_expired, R.string.camp_temp_host)
        var widths = emptyMap<Int, Float>()
        compose.setContent {
            Shell(1.5f) {
                val measurer = rememberTextMeasurer()
                val style = MaterialTheme.typography.bodyMedium
                val density = LocalDensity.current
                widths = reasons.associateWith { with(density) { measurer.measure(compose.activity.getString(it), style).size.width.toDp().value } }
            }
        }
        val room = 360f - 2 * ScreenPadding.value - 8 - 24 - 8 - 16
        compose.runOnIdle {
            for ((reason, width) in widths) assertTrue("${compose.activity.getString(reason)}: $width dp in $room dp", width <= room)
        }
    }

    @Test
    fun endOpensTheEndSheetWithEndForEveryone() {
        // 4.5 (design 3.7): the End sheet in place of "End Camp for everyone?".
        compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.End) {} } }
        val activity = compose.activity
        compose.onNodeWithText(activity.getString(R.string.camp_end_camp)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.camp_end_all)).assertHasClickAction()
        // Nobody in the Camp to pass the mic to.
        compose.onNodeWithText(activity.getString(R.string.camp_pass_or)).assertDoesNotExist()
    }

    @Test
    fun theEndSheetClosesTheShowWithOneLineOrPassesTheMicToAFriendWithAGoodbye() {
        // 4.5 (design 3.7, the owner's mockup): That's the show and Rock on are picked at first, nobody to pass the mic to.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.LEVEL)
        val ended = mutableListOf<String?>()
        val passed = mutableListOf<Pair<String, String?>>()
        compose.setContent { Shell(1f) { EndCampSheet(listOf(friend, kit), onEnd = { ended += it }, onPass = { heir, bye -> passed += heir.id to bye }, onDismiss = {}) } }
        fun chip(words: String) = compose.onNode(hasText(words) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo()
        fun chip(words: Int) = chip(activity.getString(words))
        fun button(words: String) = compose.onNode(hasText(words) and hasClickAction()).performScrollTo()
        for (words in listOf(R.string.camp_end_camp, R.string.camp_end_line, R.string.camp_end_recap)) compose.onNodeWithText(activity.getString(words)).assertExists()
        chip(R.string.camp_closing_show).assertIsSelected()
        for (words in listOf(R.string.camp_closing_goodnight, R.string.camp_closing_encore, R.string.camp_closing_none)) chip(words).assertIsNotSelected()
        val end = activity.getString(R.string.camp_end_all)
        button(end).performClick()
        chip(R.string.camp_closing_goodnight).performClick()
        button(end).performClick()
        chip(R.string.camp_closing_none).performClick()
        button(end).performClick()
        compose.runOnIdle { assertEquals(listOf("show", "goodnight", null), ended) }
        compose.onNodeWithText(activity.getString(R.string.camp_pass_or)).performScrollTo().assertExists()
        button(activity.getString(R.string.camp_pass_pick)).assertIsNotEnabled()
        chip(R.string.camp_bye_rock).assertIsSelected()
        for (words in listOf(R.string.camp_bye_cheers, R.string.camp_bye_peace, R.string.camp_bye_night, R.string.camp_bye_none)) chip(words).assertIsNotSelected()
        chip("Auk").performClick()
        button(activity.getString(R.string.camp_pass_to, "Auk")).assertIsEnabled().performClick()
        chip(R.string.camp_bye_peace).performClick()
        chip("Kit").performClick()
        button(activity.getString(R.string.camp_pass_to, "Kit")).performClick()
        chip(R.string.camp_bye_none).performClick()
        button(activity.getString(R.string.camp_pass_to, "Kit")).performClick()
        compose.runOnIdle { assertEquals(listOf("f-auk" to "rock", "f-kit" to "peace", "f-kit" to null), passed) }
        // Section 10's words.
        assertEquals("Thank you, goodnight! 🤘", activity.getString(R.string.camp_closing_goodnight))
        assertEquals("Pass the mic to Auk and leave", activity.getString(R.string.camp_pass_to, "Auk"))
    }

    @Test
    fun aOneSongAddIsDedicatedToSomeoneInTheCampWithANoteThatWaitsForAFriendAndIsCutWhole() {
        // 4.5 (design 2.3 and 3.2, the owner's mockup): Kit (the host) and Auk to pick, nobody at first; picked again, let go.
        val activity = compose.activity
        val picked = mutableListOf<Pair<CampPick, CampDedication?>>()
        val dedicate = mapOf("s-kit" to CampFace("Kit", "f-kit", you = false, host = true, away = false), "s-auk" to CampFace("Auk", "f-auk", you = false, host = false, away = false))
        compose.setContent { Shell(1f) { CampPickSheet("Harbour Bells", "Saltmarsh Choir", listOf(CampPick.ADD, CampPick.JUST_ME), "Kit", dedicate = dedicate, onPick = { pick, dedication -> picked += pick to dedication }, onDismiss = {}) } }
        fun chip(name: String) = compose.onNode(hasText(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo()
        val field = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))
        val add = compose.onNode(hasText(activity.getString(R.string.camp_add)) and hasClickAction())
        compose.onNodeWithText(activity.getString(R.string.camp_dedicate_to)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.camp_dedicate_hint)).performScrollTo().assertExists()
        chip("Kit").assertIsNotSelected()
        chip("Auk").assertIsNotSelected()
        field.performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(activity.getString(R.string.camp_dedicate_first), useUnmergedTree = true).assertExists()
        add.performScrollTo().performClick()
        chip("Auk").performClick().assertIsSelected()
        field.performScrollTo().assertIsEnabled()
        compose.onNodeWithText(activity.getString(R.string.camp_dedicate_note), useUnmergedTree = true).assertExists()
        field.performTextInput("this solo is yours 🎸")
        add.performScrollTo().performClick()
        // A ZWJ family that would end past 60 characters stays out whole.
        field.performTextReplacement("a".repeat(55) + "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67")
        add.performScrollTo().performClick()
        chip("Auk").performClick().assertIsNotSelected()
        field.performScrollTo().assertIsNotEnabled()
        add.performScrollTo().performClick()
        chip("Kit").performClick()
        compose.onNode(hasText(activity.getString(R.string.camp_just_me)) and hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(
                listOf(
                    CampPick.ADD to null,
                    CampPick.ADD to CampDedication("s-auk", "this solo is yours 🎸"),
                    CampPick.ADD to CampDedication("s-auk", "a".repeat(55)),
                    CampPick.ADD to null,
                    CampPick.JUST_ME to null,
                ),
                picked,
            )
        }
        // Section 10's words.
        assertEquals("Dedicate to… (optional)", activity.getString(R.string.camp_dedicate_to))
        assertEquals("Add a note, like: this solo is yours 🎸", activity.getString(R.string.camp_dedicate_note))
        assertEquals("Pick a friend first", activity.getString(R.string.camp_dedicate_first))
        assertEquals("Everyone sees it when the song starts. It stays in the Camp recap.", activity.getString(R.string.camp_dedicate_hint))
    }

    @Test
    fun aMemberWhoMayNotAddSuggestsTheSongWithNoDedicationAndAnAddOfSeveralSongsHasNone() {
        // 4.5 (design 2.4 and 3.4): the pick sheet says Suggest; a dedication goes only with Add.
        val activity = compose.activity
        val picked = mutableListOf<Pair<CampPick, CampDedication?>>()
        val dedicate = mapOf("s-kit" to CampFace("Kit", "f-kit", you = false, host = true, away = false))
        var picks by mutableStateOf(listOf(CampPick.SUGGEST, CampPick.JUST_ME))
        var to by mutableStateOf(dedicate)
        compose.setContent { Shell(1f) { CampPickSheet("Harbour Bells", "Saltmarsh Choir", picks, "Kit", dedicate = to, onPick = { pick, dedication -> picked += pick to dedication }, onDismiss = {}) } }
        compose.onNodeWithText(activity.getString(R.string.camp_dedicate_to)).assertDoesNotExist()
        compose.onNodeWithText(activity.getString(R.string.camp_suggest_text, "Kit"), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(activity.getString(R.string.camp_no_adding, "Kit")).assertExists()
        compose.onNode(hasText(activity.getString(R.string.camp_suggest)) and hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(CampPick.SUGGEST to null), picked) }
        // Several songs: the caller offers nobody to dedicate them to.
        picks = listOf(CampPick.ADD, CampPick.JUST_ME)
        to = emptyMap()
        compose.waitForIdle()
        compose.onNodeWithText(activity.getString(R.string.camp_dedicate_to)).assertDoesNotExist()
        compose.onNodeWithText(activity.getString(R.string.camp_suggest)).assertDoesNotExist()
        // Section 10's words.
        assertEquals("Suggest a song", activity.getString(R.string.camp_suggest_song))
        assertEquals("Suggest", activity.getString(R.string.camp_suggest))
        assertEquals("Sent to Kit. Fingers crossed 🤘", activity.getString(R.string.camp_suggest_sent, "Kit"))
        assertEquals("Kit added your song 🤘", activity.getString(R.string.camp_suggest_yes, "Kit"))
        assertEquals("Kit says not now", activity.getString(R.string.camp_suggest_no, "Kit"))
    }

    @Test
    fun whileADedicatedSongPlaysItsChipSaysWhoItIsForAndFromByTheNamesThisPhoneKnows() {
        // 4.5 (design 3.2, the owner's mockup): "✉ For Auk, from Kit" under the artist, on one line.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.LEVEL)
        val wren = HuddleState(name = "Wren", self = "s-wren", friends = listOf(kit, friend))
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))
        // Paused, so the song stays where it is whatever the clock reads.
        fun playing(by: String?, dedication: CampDedication?) = CampView(CampPhase.LISTENING, "camp-1", "f-kit", "Kit", state.copy(playing = false, by = by, dedication = dedication, members = members))
        var view by mutableStateOf(playing("s-kit", CampDedication("s-auk", "this solo is yours 🎸")))
        compose.setContent { Shell(1f) { Box(Modifier.width(360.dp)) { CampDedicationChip(view, wren) } } }
        val forAuk = activity.getString(R.string.camp_dedicated, "Auk", "Kit")
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(forAuk).assertExists().fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        assertFalse("\"$forAuk\" is cut", results.single().isLineEllipsized(0))
        view = playing("s-kit", CampDedication("s-wren"))
        compose.onNodeWithText(activity.getString(R.string.camp_dedicates_you, "Kit")).assertExists()
        view = playing("s-wren", CampDedication("s-auk"))
        compose.onNodeWithText(activity.getString(R.string.camp_dedicated, "Auk", activity.getString(R.string.camp_you))).assertExists()
        for (none in listOf(playing("s-kit", null), playing("s-kit", CampDedication("s-gone")), playing("s-gone", CampDedication("s-auk")))) {
            view = none
            compose.onNodeWithText("Auk", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Kit", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun theFaceOfWhoAddedTheSongPlayingShowsOnEveryPhoneAsTheCampQueueNamesThemAndTalkBackReadsIt() {
        // The owner on 4.5: "in camp when someone add song and start playing I would like to show who add it and show for
        // everyone"; their pick, design 1B: the face by the title. Auk added the song: Wren hosts, Linnet listens too.
        val activity = compose.activity
        val wrenFriend = Friend("f-wren", "Wren", "o-wren", "i-wren", "ok", "ik", "j-wren", addedAt = 1, self = "s-wren", level = Messages.LEVEL)
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Linnet", CampMemberState.LISTENING, "s-linnet"))
        // Paused, so the song stays where it is whatever the clock reads.
        val playing = state.copy(playing = false, by = "s-auk", members = members)
        val wrens = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend)) to CampView(CampPhase.HOSTING, "camp-1", null, "Wren", playing, ownQueue = true)
        val auks = HuddleState(name = "Auk", self = "s-auk", friends = listOf(wrenFriend)) to CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", playing)
        val linnets = HuddleState(name = "Linnet", self = "s-linnet", friends = listOf(wrenFriend, friend.copy(rename = "Aukie"))) to auks.second
        var phone by mutableStateOf(wrens)
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalPhotos provides photos) { Box(Modifier.size(64.dp).testTag(CHIP)) { CampAddedFace(phone.second, phone.first, Modifier) } } } }
        fun added() = compose.onAllNodes(hasContentDescription(activity.getString(R.string.camp_added_by, ""), substring = true)).fetchSemanticsNodes().map { it.config[SemanticsProperties.ContentDescription].joinToString() }
        assertEquals(listOf(activity.getString(R.string.camp_added_by, "Auk")), added())
        assertTrue("Auk's face on the host's phone", shown(CHIP, AUK_PHOTO).size > FACE_PX)
        phone = auks
        compose.waitForIdle()
        assertEquals(listOf(activity.getString(R.string.camp_added_by_you)), compose.onAllNodes(hasContentDescription(activity.getString(R.string.camp_added_by_you))).fetchSemanticsNodes().map { it.config[SemanticsProperties.ContentDescription].joinToString() })
        assertTrue("your own face on Auk's phone", shown(CHIP, OWN_PHOTO).size > FACE_PX && shown(CHIP, AUK_PHOTO).isEmpty())
        // Linnet calls Auk Aukie.
        phone = linnets
        compose.waitForIdle()
        assertEquals(listOf(activity.getString(R.string.camp_added_by, "Aukie")), added())
        assertTrue("Auk's face on Linnet's phone", shown(CHIP, AUK_PHOTO).size > FACE_PX)
        // Not Linnet's friend: by the host's name for them.
        phone = linnets.first.copy(friends = listOf(wrenFriend)) to linnets.second
        compose.waitForIdle()
        assertEquals(listOf(activity.getString(R.string.camp_added_by, "Auk")), added())
        // The next song is Linnet's: the face follows it.
        phone = wrens.first to wrens.second.copy(state = playing.copy(by = "s-linnet"))
        compose.waitForIdle()
        assertEquals(listOf(activity.getString(R.string.camp_added_by, "Linnet")), added())
        // A KJB 4.2 host's state names no one; one who left and is not your friend is no one this phone knows.
        for (by in listOf(null, "s-gone")) {
            phone = linnets.first to linnets.second.copy(state = playing.copy(by = by))
            compose.waitForIdle()
            assertEquals(emptyList<String>(), added())
            assertTrue(shown(CHIP, AUK_PHOTO).isEmpty())
        }
    }

    @Test
    fun aSongsStartFloatsAddedByJustAboveTheFaceFor4SecondsItsTailOnTheFaceAndATapOnTheFaceShowsItAgain() {
        // Design 1B: "added by Auk" just above the face, between the cover and the title, as each song starts, then gone; a
        // tap on the face brings it back.
        val activity = compose.activity
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Linnet", CampMemberState.LISTENING, "s-linnet"))
        val wren = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend))
        var view by mutableStateOf(CampView(CampPhase.HOSTING, "camp-1", null, "Wren", state.copy(playing = false, by = "s-auk", members = members), ownQueue = true))
        var direction by mutableStateOf(LayoutDirection.Ltr)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell(1f) {
                CompositionLocalProvider(LocalPhotos provides photos, LocalLayoutDirection provides direction) {
                    // As the player lays them out: the cover's box, then the face at the title row's start, 12 dp under it.
                    Column(Modifier.width(360.dp)) {
                        Box(Modifier.fillMaxWidth().height(240.dp).testTag(COVER))
                        Box(Modifier.fillMaxWidth().padding(top = 12.dp)) { CampAddedFace(view, wren, Modifier) }
                    }
                }
            }
        }
        fun bubbles() = compose.onAllNodesWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().size
        fun face(name: String) = compose.onNodeWithContentDescription(activity.getString(R.string.camp_added_by, name))
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, bubbles())
        assertTrue("Auk's face in it", shown(CAMP_BUBBLE_TAG, AUK_PHOTO).size > FACE_PX)
        // Decorative to TalkBack, which reads the face.
        compose.onNodeWithText(activity.getString(R.string.camp_added_by, "Auk"), useUnmergedTree = true).assertDoesNotExist()
        for (rtl in listOf(false, true)) {
            direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            compose.waitForIdle()
            compose.mainClock.advanceTimeByFrame()
            val tail = compose.onNodeWithTag(CAMP_BUBBLE_TAIL_TAG, useUnmergedTree = true).getBoundsInRoot()
            val bubble = compose.onNodeWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).getBoundsInRoot()
            val at = face("Auk").getBoundsInRoot()
            assertEquals("right to left $rtl: the tail at $tail, the face at $at", ((at.left + at.right) / 2).value, ((tail.left + tail.right) / 2).value, 1f)
            assertTrue("right to left $rtl: the tail at $tail under the bubble at $bubble", tail.top >= bubble.bottom - 1.dp && tail.bottom <= at.top)
            val cover = compose.onNodeWithTag(COVER).getBoundsInRoot()
            assertTrue("right to left $rtl: the bubble at $bubble, just above the face's touch box, 12 dp under the cover at $cover", bubble.left >= 0.dp && bubble.right <= 360.dp && bubble.top >= cover.top && bubble.bottom <= cover.bottom + 12.dp)
        }
        compose.mainClock.advanceTimeBy(2_800)
        assertEquals("still there at 3.9 s", 1, bubbles())
        compose.mainClock.advanceTimeBy(600)
        assertEquals("gone by 4.5 s", 0, bubbles())
        // The next song, Linnet's: theirs as it starts.
        view = view.copy(state = view.state!!.copy(song = CardSong("Brass Bell", "Kit Calloway", null, 180_000), hash = "h-bell", by = "s-linnet"))
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, bubbles())
        compose.mainClock.advanceTimeBy(3_500)
        assertEquals(0, bubbles())
        // A tap on the face shows it again.
        face("Linnet").assertHasClickAction().performClick()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, bubbles())
        compose.mainClock.advanceTimeBy(3_500)
        assertEquals(0, bubbles())
        // The same recording again on the host's own queue (no Timeline entry), Auk's this time: theirs as it starts. The
        // same person's same recording twice stays quiet; its words would not change.
        view = view.copy(state = view.state!!.copy(by = "s-auk"))
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("Auk's h-bell after Linnet's", 1, bubbles())
    }

    @Test
    fun rightToLeftTooTheBubblePopsFromItsTailOnTheFace() {
        // Opus r2 P3-1: mid-pop, the tail is the still point of the scale, so it stays over the face as the bubble grows.
        val activity = compose.activity
        val wren = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend))
        val view = CampView(CampPhase.HOSTING, "camp-1", null, "Wren", state.copy(playing = false, by = "s-auk"), ownQueue = true)
        var direction by mutableStateOf(LayoutDirection.Ltr)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell(1f) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    Column(Modifier.width(360.dp)) {
                        Box(Modifier.fillMaxWidth().height(240.dp))
                        Box(Modifier.fillMaxWidth().padding(top = 12.dp)) { CampAddedFace(view, wren, Modifier) }
                    }
                }
            }
        }
        val face = compose.onNodeWithContentDescription(activity.getString(R.string.camp_added_by, "Auk"))
        compose.mainClock.advanceTimeBy(5_000)
        for (rtl in listOf(false, true)) {
            direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            compose.waitForIdle()
            face.performClick()
            compose.mainClock.advanceTimeBy(100)
            val tail = compose.onNodeWithTag(CAMP_BUBBLE_TAIL_TAG, useUnmergedTree = true).getBoundsInRoot()
            val mid = compose.onNodeWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).getBoundsInRoot()
            val at = face.getBoundsInRoot()
            assertEquals("right to left $rtl, mid-pop: the tail at $tail, the face at $at", ((at.left + at.right) / 2).value, ((tail.left + tail.right) / 2).value, 1f)
            compose.mainClock.advanceTimeBy(1_000)
            val full = compose.onNodeWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).getBoundsInRoot()
            assertTrue("right to left $rtl: still growing at $mid, grown at $full", mid.right - mid.left < full.right - full.left)
            compose.mainClock.advanceTimeBy(4_000)
        }
    }

    @Test
    fun aDedicatedSongShowsTheFaceAndItsChipButNoBubbleSoWhoAddedItIsNamedOnce() {
        // Design 1B: the dedication's chip ("Auk dedicates this to you") names who added it already.
        val activity = compose.activity
        val kit = friend.copy(id = "f-kit", name = "Kit", self = "s-kit")
        val wren = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend, kit))
        var view by mutableStateOf(CampView(CampPhase.HOSTING, "camp-1", null, "Wren", state.copy(playing = false, by = "s-auk", dedication = CampDedication("s-wren")), ownQueue = true))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell(1f) {
                Column(Modifier.width(360.dp)) {
                    Box(Modifier.fillMaxWidth().height(240.dp))
                    CampAddedFace(view, wren, Modifier)
                    CampDedicationChip(view, wren)
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(activity.getString(R.string.camp_dedicates_you, "Auk")).assertExists()
        // The face stays, with nothing to show on a tap.
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_added_by, "Auk")).assertHasNoClickAction()
        assertEquals(0, compose.onAllNodesWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithText(activity.getString(R.string.camp_added_by, "Auk"), substring = true, useUnmergedTree = true).assertDoesNotExist()
        // Opus r2 P3-2: Kit, a friend, dedicated it and left the Camp, so no chip names them; the bubble and the tap do.
        view = view.copy(state = view.state!!.copy(by = "s-kit"))
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(activity.getString(R.string.camp_dedicates_you, "Kit")).assertDoesNotExist()
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_added_by, "Kit")).assertHasClickAction()
        assertEquals(1, compose.onAllNodesWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun theFaceSitsAtTheTitlesStartBesideItsWordsAtFontOneAndAHalfAndTheTitleStillEndsInDotsRightToLeftToo() {
        val activity = compose.activity
        val wren = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend))
        val view = hosting.copy(state = state.copy(playing = false, by = "s-auk"))
        val ui = ui("/storage/emulated/0/Music/Made up/$LONG")
        var direction by mutableStateOf(LayoutDirection.Ltr)
        compose.setContent {
            Shell(1.5f) {
                // The dots are Reduce motion's; scrolling, the marquee tests below.
                CompositionLocalProvider(LocalLayoutDirection provides direction, LocalReducedMotion provides true) {
                    Column(Modifier.width(360.dp)) { TitleAndLinks(ui, LibrarySettings(), book = null, react = {}, face = { CampAddedFace(view, wren, Modifier.align(Alignment.CenterStart)) }, onChapters = {}) }
                }
            }
        }
        for (rtl in listOf(false, true)) {
            direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            compose.waitForIdle()
            val title = compose.onNodeWithText(LONG)
            val layout = mutableListOf<TextLayoutResult>().also { title.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
            assertEquals(1, layout.lineCount)
            assertTrue("the title ends in dots", layout.isLineEllipsized(0))
            val words = title.getBoundsInRoot()
            val face = compose.onNodeWithContentDescription(activity.getString(R.string.camp_added_by, "Auk")).getBoundsInRoot()
            val at = "right to left $rtl: the face at $face, the title at $words"
            if (rtl) assertTrue(at, face.left >= words.right - 0.5.dp && face.right <= 360.dp + 0.5.dp) else assertTrue(at, face.right <= words.left + 0.5.dp && face.left >= -0.5.dp)
            assertEquals(at, ((words.top + words.bottom) / 2).value, ((face.top + face.bottom) / 2).value, 1f)
        }
    }

    @Test
    fun theFaceAndItsBubbleTakeNoHeightFromTheCoverAt360() = addedTakesNoHeight()

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun theFaceAndItsBubbleTakeNoHeightFromTheCoverAt320() = addedTakesNoHeight()

    @Test
    @Config(qualifiers = "w800dp-h400dp-xhdpi")
    fun theFaceAndItsBubbleTakeNoHeightFromTheCoverInLandscape() = addedTakesNoHeight()

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun theFaceAndItsBubbleTakeNoHeightFromTheCoverAt412() = addedTakesNoHeight()

    @Test
    fun aCampQueueRowSaysWhoItsSongIsForAfterWhoAddedIt() {
        // 4.5 (design 3.2, section 10's queue "For %s"): "added by Wren · For Auk".
        val activity = compose.activity
        val auk = CampFace("Auk", "f-auk", you = false, host = false, away = false)
        val rows = listOf(
            CampQueueRow(lantern, "Wren", now = true, local = null, to = auk),
            CampQueueRow(CardSong("Copper Sky", "Kestrel", null, 187_000), "Kit", now = false, local = null, to = CampFace("Wren", "s-wren", you = true, host = false, away = false)),
            CampQueueRow(CardSong("Tide Bell", "Rook Ellery", null, 190_000), null, now = false, local = null, to = auk),
        )
        compose.setContent { Shell(1f) { CampQueueSheet(rows, "", onAdd = null, onPlay = null, onOut = null, onMove = null, reorder = null, handle = { _, _, _ -> }, onDismiss = {}) } }
        val forAuk = activity.getString(R.string.camp_queue_for, "Auk")
        compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by, "Wren") + " · " + forAuk, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by, "Kit") + " · " + activity.getString(R.string.camp_queue_for, activity.getString(R.string.camp_you_in_list)), useUnmergedTree = true).assertExists()
        compose.onNodeWithText("· $forAuk", useUnmergedTree = true).assertExists()
        assertEquals("For Auk", forAuk)
    }

    @Test
    fun aMembersLeaveSheetSaysGoodbyeWithOneLineOrJustLeaves() {
        // 4.5 (design 3.7): Leave the Camp, Say goodbye with Rock on picked at first, then Leave.
        val activity = compose.activity
        val left = mutableListOf<String?>()
        compose.setContent { Shell(1f) { LeaveCampSheet(onLeave = { left += it }, onDismiss = {}) } }
        fun chip(words: Int) = compose.onNode(hasText(activity.getString(words)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo()
        compose.onNodeWithText(activity.getString(R.string.camp_leave_camp)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.camp_say_goodbye)).assertExists()
        chip(R.string.camp_bye_rock).assertIsSelected()
        for (words in listOf(R.string.camp_bye_cheers, R.string.camp_bye_peace, R.string.camp_bye_night, R.string.camp_bye_none)) chip(words).assertIsNotSelected()
        val leave = compose.onNode(hasText(activity.getString(R.string.camp_leave)) and hasClickAction())
        leave.performScrollTo().performClick()
        chip(R.string.camp_bye_cheers).performClick()
        leave.performScrollTo().performClick()
        chip(R.string.camp_bye_none).performClick()
        leave.performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("rock", "cheers", null), left) }
    }

    @Test
    fun aBannerWithTwoActionsHasEachItsOwnButtonOf48DpAndNoTapOnTheBarItself() {
        // 4.5 (design 5.3): CampBar's optional second action, the host's Keep and Skip (and Not now and Add), at 360 dp and
        // twice the font.
        val activity = compose.activity
        val wants = activity.getString(R.string.camp_skip_wants, 2, 3)
        val asked = activity.getString(R.string.camp_skip_asked, ListFormatter.getInstance().format(listOf("Wren", "Auk")))
        val keep = activity.getString(R.string.camp_keep)
        val skip = activity.getString(R.string.camp_skip)
        val done = mutableListOf<String>()
        compose.setContent {
            Shell(2f) {
                Box(Modifier.width(360.dp)) {
                    CampBar(wants, skip, below = { Text(asked) }, second = keep, onSecond = { done += "keep" }) { done += "skip" }
                }
            }
        }
        compose.onNodeWithText(asked).assertExists()
        compose.onNode(hasText(wants) and hasClickAction()).assertDoesNotExist()
        for (words in listOf(keep, skip)) {
            val button = compose.onNode(hasText(words) and hasClickAction())
            val bounds = button.getBoundsInRoot()
            assertTrue("$words at $bounds", bounds.bottom - bounds.top >= 48.dp - 0.5.dp && bounds.right - bounds.left >= 48.dp - 0.5.dp)
            button.performClick()
        }
        compose.runOnIdle { assertEquals(listOf("keep", "skip"), done) }
        assertEquals("2 of 3 want to skip", wants)
        assertEquals("Wren and Auk asked", asked)
        assertEquals("Keep", keep)
    }

    @Test
    fun whoIsInTheCampSaysWhoGrabsADrinkOrLostConnectionAndAMembersOwnRowTogglesTheirDrink() {
        // 4.5 (design 3.7, the owner's mockup): in place of where they are; the toggle on your own row in a social Camp.
        val activity = compose.activity
        var drinking by mutableStateOf(false)
        var social by mutableStateOf(true)
        val toggled = mutableListOf<Boolean>()
        compose.setContent {
            Shell(1f) {
                CampMembersSheet(
                    listOf(
                        CampFace("Kit", "f-kit", you = false, host = true, away = false),
                        CampFace("Auk", "f-auk", you = false, host = false, away = false, drink = true),
                        CampFace("Moss", "s-moss", you = false, host = false, away = true, lost = true),
                        CampFace("Wren", "s-wren", you = true, host = false, away = false, drink = drinking),
                    ),
                    getting = false,
                    onDrink = if (social) { on -> toggled += on } else null,
                    onDismiss = {},
                )
            }
        }
        val drink = activity.getString(R.string.camp_drink)
        val back = activity.getString(R.string.camp_drink_back)
        val you = activity.getString(R.string.camp_you)
        compose.onNode(hasText("Auk") and hasText(drink)).assertExists()
        compose.onNode(hasText("Moss") and hasText(activity.getString(R.string.camp_lost))).assertExists()
        compose.onNode(hasText("Kit") and hasText("${activity.getString(R.string.camp_host)} · ${activity.getString(R.string.camp_listening)}")).assertExists()
        compose.onNode(hasText(drink) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf(true), toggled) }
        drinking = true
        compose.onNode(hasText("Wren") and hasText("$you · $drink")).assertExists()
        compose.onNode(hasText(back) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf(true, false), toggled) }
        social = false
        compose.waitForIdle()
        compose.onNode(hasText(back) and hasClickAction()).assertDoesNotExist()
        compose.onNode(hasText(drink) and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun theTitleHasTheWholeWidthAndArtistAndAlbumAreOneLineCutAtItsEnd() {
        val song = song("Music/Made up/long.mp3", title = "A Made-up Song Whose Title Runs On and On Past Two Lines Easily Here", artist = "The Made-up Orchestra of Very Long Names", album = "An Album")
        val book = QueueBook().play(listOf(song.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        val ui = playerUi(book, Repeat.OFF, place = null, Transport(), library = Library.of(listOf(song), Settings()), now = 0)!!
        // With Reduce motion, as before the marquee; scrolling, the marquee tests below.
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalReducedMotion provides true) { Column(Modifier.width(312.dp).testTag(BAND)) { TitleAndLinks(ui, LibrarySettings(), book = null, onChapters = {}) } } } }
        val activity = compose.activity
        // fx5 (item 8): no Share or Send beside the title.
        compose.onNodeWithContentDescription(activity.getString(R.string.share)).assertDoesNotExist()
        compose.onNodeWithContentDescription(activity.getString(R.string.huddle_send)).assertDoesNotExist()
        val title = compose.onNodeWithText(song.title).getBoundsInRoot()
        assertEquals(312f, (title.right - title.left).value, 1f)
        // fx5 (item 7): "Artist · Album" is one text on one line, the artist first and the end cut.
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("${song.artist} · ${song.album}", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        assertEquals(1, results.single().lineCount)
        assertTrue(results.single().isLineEllipsized(0))
    }

    private var marqueeSong by mutableStateOf(song("Music/Made up/long.mp3", title = MARQUEE_TITLE, artist = MARQUEE_ARTIST, album = "An Album"))
    private var marqueeCamp by mutableStateOf(false)
    private var marqueeDirection by mutableStateOf(LayoutDirection.Ltr)
    private var marqueeWidth by mutableStateOf(312.dp)
    private var reducedMotion by mutableStateOf(false)
    private var headed by mutableStateOf(true)
    private val marqueeNav = Navigator(NavState.start(DockTab.LIBRARY))

    // One book for the test, so each song set is the queue's next item, as a song change is.
    private var marqueeBook = QueueBook()

    /** The player's title and "Artist · Album" lines for [marqueeSong] (from the library, so both names open their pages), [marqueeWidth] wide, the clock held. */
    private fun titleLines() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell(fontScale) {
                CompositionLocalProvider(LocalNavigator provides marqueeNav, LocalReducedMotion provides reducedMotion, LocalLayerHeaded provides headed, LocalLayoutDirection provides marqueeDirection) {
                    val ui = remember(marqueeSong) {
                        marqueeBook = marqueeBook.play(listOf(marqueeSong.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
                        playerUi(marqueeBook, Repeat.OFF, place = null, Transport(), library = Library.of(listOf(marqueeSong), Settings()), now = 0)!!
                    }
                    Column(Modifier.requiredWidth(marqueeWidth).testTag(BAND)) { TitleAndLinks(ui, LibrarySettings(), book = null, react = if (marqueeCamp) ({}) else null, onChapters = {}) }
                }
            }
        }
        settle()
    }

    /** A change the test made, applied and drawn: with the clock held, time alone does not send it (as the rain test waits). */
    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(32)
    }

    private fun meta() = "${marqueeSong.artist} · ${marqueeSong.album}"

    /** The title as drawn: basicMarquee moves the drawing alone, its node stays put. */
    private fun titleFrame() = compose.onNodeWithText(marqueeSong.title).captureToImage().asAndroidBitmap()

    /** "Artist · Album" as TalkBack has it: its box, the room the line shows in. */
    private fun line() = compose.onNodeWithText(meta()).fetchSemanticsNode().let { Rect(it.positionInRoot, it.size.toSize()) }

    /** "Artist · Album" as drawn in its box. */
    private fun lineFrame() = compose.onNodeWithText(meta()).captureToImage().asAndroidBitmap()

    private fun band() = compose.onNodeWithTag(BAND).fetchSemanticsNode().boundsInRoot

    private fun layoutOf(words: String) =
        mutableListOf<TextLayoutResult>().also { compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()

    /** How far, in px, [after]'s words sit right of [before]'s: the shift that best lines up their columns' ink. */
    private fun drift(before: Bitmap, after: Bitmap): Int {
        fun ink(frame: Bitmap) = IntArray(frame.width) { x -> (0 until frame.height).sumOf { y -> frame.getPixel(x, y).let { (it shr 16 and 0xFF) + (it shr 8 and 0xFF) + (it and 0xFF) } } }
        val a = ink(before)
        val b = ink(after)
        return (-DRIFT_REACH..DRIFT_REACH).minBy { shift -> (DRIFT_REACH until a.size - DRIFT_REACH).sumOf { x -> abs(a[x] - b[x + shift]).toLong() } }
    }

    @Test
    fun aLongTitleAndItsArtistLineWaitOneAndAHalfSecondsThenScrollKeepLoopingAndWaitAgainForTheNextSong() {
        // The owner, 2026-12-13: "make the title auto-scroll so you can read it, like any other media player".
        titleLines()
        for (round in 1..2) {
            val title = titleFrame()
            val line = lineFrame()
            compose.mainClock.advanceTimeBy(1_200)
            assertTrue("round $round: the title waits 1.5 s", title.sameAs(titleFrame()))
            assertTrue("round $round: the line waits 1.5 s", line.sameAs(lineFrame()))
            compose.mainClock.advanceTimeBy(1_000)
            assertFalse("round $round: the title scrolls by 2.2 s", title.sameAs(titleFrame()))
            assertFalse("round $round: the line scrolls by 2.2 s", line.sameAs(lineFrame()))
            // The next song, its words as long: still again for 1.5 s.
            marqueeSong = song("Music/Made up/next.mp3", title = "Another Made-up Song Whose Long Title Also Runs Well Past the Player's Width", artist = MARQUEE_ARTIST, album = "Another Album Whose Name Runs On")
            settle()
        }
        // Past basicMarquee's own three loops, both lines still go round.
        compose.mainClock.advanceTimeBy(200_000)
        val samples = List(3) { (titleFrame() to lineFrame()).also { compose.mainClock.advanceTimeBy(1_250) } }
        assertFalse("the title still scrolls after 200 s", samples.zipWithNext().all { (a, b) -> a.first.sameAs(b.first) })
        assertFalse("the line still scrolls after 200 s", samples.zipWithNext().all { (a, b) -> a.second.sameAs(b.second) })
    }

    @Test
    fun theNextSongOfTheSameAlbumStartsBothLinesOverEvenWithTheSameWords() {
        // The council (marquee r1, B2): the title started over only on a new width and the line only on new words, so
        // the next song of an album, its title as wide, went on from where the last one was.
        titleLines()
        val title = titleFrame()
        val line = lineFrame()
        compose.mainClock.advanceTimeBy(4_000)
        assertFalse("the title scrolls", title.sameAs(titleFrame()))
        assertFalse("the line scrolls", line.sameAs(lineFrame()))
        // Another take of the song on the same album: the same words, so the same width, as the queue's next item.
        marqueeSong = song("Music/Made up/long (live).mp3", title = MARQUEE_TITLE, artist = MARQUEE_ARTIST, album = "An Album")
        settle()
        assertTrue("the title starts over", title.sameAs(titleFrame()))
        assertTrue("the line starts over", line.sameAs(lineFrame()))
        compose.mainClock.advanceTimeBy(1_200)
        assertTrue("the title waits 1.5 s again", title.sameAs(titleFrame()))
        assertTrue("the line waits 1.5 s again", line.sameAs(lineFrame()))
        compose.mainClock.advanceTimeBy(1_000)
        assertFalse("then the title scrolls", title.sameAs(titleFrame()))
        assertFalse("then the line scrolls", line.sameAs(lineFrame()))
    }

    @Test
    fun bothLinesMoveThirtyDpASecondAndWaitTwoSecondsAtTheEndOfEachLoop() {
        // Short enough past the width to loop within a few dozen seconds.
        marqueeSong = song("Music/Made up/short.mp3", title = "A Made-up Song Whose Title Runs Past", artist = MARQUEE_ARTIST, album = "An Album")
        titleLines()
        val starts = listOf(titleFrame(), lineFrame())
        compose.mainClock.advanceTimeBy(2_000)
        val before = listOf(titleFrame(), lineFrame())
        compose.mainClock.advanceTimeBy(600)
        val after = listOf(titleFrame(), lineFrame())
        for (i in 0..1) {
            val which = if (i == 0) "title" else "line"
            assertEquals("the $which moves 30 dp/s, 0.6 s of it", -30 * 0.6f * compose.density.density, drift(before[i], after[i]).toFloat(), 3f)
            // Back at its start at the loop's end (sampled each 250 ms), then 2 s before it moves again (each 50 ms).
            fun frame() = if (i == 0) titleFrame() else lineFrame()
            // Out of a wait it may be in (the title's search ran the line's clock too) first. The clock moves in whole
            // frames, so the times are its own.
            while (starts[i].sameAs(frame())) compose.mainClock.advanceTimeBy(250)
            val from = compose.mainClock.currentTime
            var seen = from
            while (!starts[i].sameAs(frame())) {
                assertTrue("the $which loops within 60 s", compose.mainClock.currentTime - from < 60_000)
                seen = compose.mainClock.currentTime
                compose.mainClock.advanceTimeBy(250)
            }
            val back = compose.mainClock.currentTime
            while (starts[i].sameAs(frame())) compose.mainClock.advanceTimeBy(50)
            val moved = compose.mainClock.currentTime
            assertTrue("the $which waits 2 s at its loop's end: back between $seen and $back, moving by $moved", moved - back <= 2_070 && moved - seen >= 2_000)
        }
    }

    @Test
    fun aShortTitleAndArtistLineStayStillAndCentredAsBefore() {
        marqueeSong = song("Music/Made up/Paper Lantern.mp3", title = "Paper Lantern", artist = "Kit Calloway", album = "Harbour Glass")
        titleLines()
        for (camp in listOf(false, true)) {
            marqueeCamp = camp
            settle()
            val still = titleFrame()
            val line = lineFrame()
            compose.mainClock.advanceTimeBy(6_000)
            assertTrue("camp $camp: the title holds still", still.sameAs(titleFrame()))
            assertTrue("camp $camp: the line holds still", line.sameAs(lineFrame()))
            // Its ink, as drawn: the text layout TalkBack's action gives back is laid out unbounded under the marquee.
            val ink = still.let { frame -> (0 until frame.width).filter { x -> (0 until frame.height).any { y -> frame.getPixel(x, y) != frame.getPixel(0, 0) } } }
            assertEquals("camp $camp: the title is centred, its ink ${ink.first()}..${ink.last()} of ${still.width}", still.width / 2f, (ink.first() + ink.last()) / 2f, 3f)
            assertEquals("camp $camp: the line is centred", band().center.x, line().center.x, 1f)
        }
    }

    @Test
    fun withReduceMotionNothingScrollsAndBothLinesEndInDotsAsBefore() {
        reducedMotion = true
        titleLines()
        for (camp in listOf(false, true)) {
            marqueeCamp = camp
            settle()
            val title = titleFrame()
            val line = lineFrame()
            compose.mainClock.advanceTimeBy(6_000)
            assertTrue("camp $camp: the title holds still", title.sameAs(titleFrame()))
            assertTrue("camp $camp: the line holds still", line.sameAs(lineFrame()))
            val words = layoutOf(marqueeSong.title)
            assertEquals("camp $camp", if (camp) 1 else 2, words.lineCount)
            assertTrue("camp $camp: the title ends in dots", words.isLineEllipsized(words.lineCount - 1))
            assertTrue("camp $camp: the line ends in dots", layoutOf(meta()).isLineEllipsized(0))
        }
    }

    @Test
    fun aPlayerOnItsWayOutHoldsBothLinesStillAtTheirStartWithNoReflow() {
        // The council (marquee r1, B3): the title went from one line to two as the player closed. Off its layer's head
        // (LocalLayerHeaded), as a closing player is; under the queue or a view over it, see
        // bothLinesHoldStillUnderTheQueueAndUnderAViewOverThePlayerAndStartOverAfter.
        titleLines()
        for (camp in listOf(false, true)) {
            marqueeCamp = camp
            headed = true
            settle()
            val title = titleFrame()
            val line = lineFrame()
            compose.mainClock.advanceTimeBy(3_000)
            val height = band().height
            headed = false
            settle()
            compose.mainClock.advanceTimeBy(6_000)
            assertTrue("camp $camp: the title holds still at its start", title.sameAs(titleFrame()))
            assertTrue("camp $camp: the line holds still at its start", line.sameAs(lineFrame()))
            assertEquals("camp $camp: no taller or shorter", height, band().height, 0.5f)
            val words = layoutOf(marqueeSong.title)
            assertEquals("camp $camp: one line", 1, words.lineCount)
            assertFalse("camp $camp: no dots", words.isLineEllipsized(0))
        }
    }

    @Test
    fun aScrollingTitleAndArtistLineGiveTalkBackTheirWholeWordsOnceInBoxesThatStayOnTheirRoom() {
        // The council (marquee r1, B4): the line's words were TalkBack's, and they slid out of its room for a few
        // seconds each loop, its box with them.
        titleLines()
        val room = band().let { Rect(it.left + 4 * compose.density.density, it.top, it.right - 4 * compose.density.density, it.bottom) }
        val title = compose.onNodeWithText(MARQUEE_TITLE).fetchSemanticsNode().boundsInRoot
        repeat(12) { tick ->
            compose.mainClock.advanceTimeBy(2_500)
            val at = "at ${(tick + 1) * 2.5} s"
            assertEquals(at, listOf(MARQUEE_TITLE), compose.onNodeWithText(MARQUEE_TITLE).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text })
            assertEquals("$at: the title's box", title, compose.onNodeWithText(MARQUEE_TITLE).fetchSemanticsNode().boundsInRoot)
            // TalkBack's tree, the merged one: the unmerged one keeps what a node above cleared, for tests.
            assertEquals(at, 1, compose.onAllNodesWithText(meta()).fetchSemanticsNodes().size)
            assertEquals(at, listOf(meta()), compose.onNodeWithText(meta()).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text })
            assertEquals("$at: the line's box", room.left, line().left, 1f)
            assertEquals("$at: the line's box", room.right, line().right, 1f)
        }
        // Each name still opens its page from TalkBack: by its link in the words, and by its action.
        val node = compose.onNodeWithText(meta()).fetchSemanticsNode()
        assertEquals(listOf("artist", "album"), node.config[SemanticsProperties.Text].single().getLinkAnnotations(0, meta().length).map { (it.item as LinkAnnotation.Clickable).tag })
        for ((name, page) in listOf(MARQUEE_ARTIST to Page.Artist(MARQUEE_ARTIST), "An Album" to Page.Album(albumKey(marqueeSong)!!))) {
            val action = node.config[SemanticsActions.CustomActions].single { it.label == name }
            compose.runOnIdle { action.action() }
            compose.runOnIdle { assertEquals(name, page, marqueeNav.state.pages.last()) }
        }
    }

    @Test
    fun theArtistAndTheAlbumOpenWhereTheyAreDrawnWhileTheLineScrolls() {
        // basicMarquee moves only the drawing: a tap would land on the words that were there before. Where each name
        // sits in the words, read off the line with Reduce motion in a band wide enough to keep them whole.
        reducedMotion = true
        marqueeWidth = 1_000.dp
        titleLines()
        val whole = layoutOf(meta())
        val names = listOf("An Album" to Page.Album(albumKey(marqueeSong)!!), "Names" to Page.Artist(MARQUEE_ARTIST)).map { (words, page) ->
            Triple(words, page, whole.getBoundingBox(meta().indexOf(words) + 1).center.x - whole.getLineLeft(0))
        }
        reducedMotion = false
        marqueeWidth = 312.dp
        settle()
        val start = line().left
        // 1.5 s still, then 3 s at 30 dp/s (bothLinesMoveThirtyDpASecondAndWaitTwoSecondsAtTheEndOfEachLoop).
        compose.mainClock.advanceTimeBy(4_500)
        val moved = 3 * 30 * compose.density.density
        for ((words, page, x) in names) {
            val at = Offset(start + x - moved, line().center.y)
            assertTrue("$words at $at shows in ${band()}", at.x > band().left && at.x < band().right)
            compose.onRoot().performTouchInput { click(at) }
            compose.runOnIdle { assertEquals(words, page, marqueeNav.state.pages.last()) }
        }
    }

    @Test
    fun theTitleAndArtistLinesTakeNoMoreHeightWhileTheyScrollAtFontOneAndOneAndAHalf() {
        titleLines()
        for (short in listOf(false, true)) {
            // A title on one line, its line still too long: the same height either way, solo too.
            if (short) marqueeSong = song("Music/Made up/Paper Lantern.mp3", title = "Paper Lantern", artist = MARQUEE_ARTIST, album = "An Album")
            for (scale in listOf(1f, 1.5f)) {
                for (camp in listOf(false, true)) {
                    fontScale = scale
                    marqueeCamp = camp
                    val heights = listOf(true, false).map { reduced ->
                        reducedMotion = reduced
                        settle()
                        band().height to line().height
                    }
                    val at = "short $short, font $scale, camp $camp: with Reduce motion ${heights[0]}, scrolling ${heights[1]}"
                    if (camp || short) assertEquals(at, heights[0].first, heights[1].first, 0.5f) else assertTrue(at, heights[1].first <= heights[0].first + 0.5f)
                    assertEquals(at, heights[0].second, heights[1].second, 0.5f)
                }
            }
        }
    }

    @Test
    fun bothLinesScrollTheWayTheirWordsReadAnArabicTitleFromItsRightEvenOnAnEnglishPhoneInACampToo() {
        titleLines()
        for (camp in listOf(false, true)) {
            for (rtlPhone in listOf(false, true)) {
                for (arabic in listOf(true, false)) {
                    marqueeCamp = camp
                    marqueeDirection = if (rtlPhone) LayoutDirection.Rtl else LayoutDirection.Ltr
                    marqueeSong = if (arabic) song("Music/Made up/arabic.mp3", title = ARABIC_TITLE, artist = ARABIC_ARTIST, album = "ألبوم البحر") else song("Music/Made up/long.mp3", title = MARQUEE_TITLE, artist = MARQUEE_ARTIST, album = "An Album")
                    reducedMotion = true
                    settle()
                    val cut = lineFrame()
                    reducedMotion = false
                    settle()
                    val at = "camp $camp, an ${if (rtlPhone) "Arabic" else "English"} phone, ${if (arabic) "Arabic" else "English"} words"
                    // Still, the line shows its start as the dotted one does: an Arabic one's right end, an English one's left;
                    // the dotted one, centred, sits up to half a letter and its dots in from that end.
                    val off = drift(cut, lineFrame())
                    assertTrue("$at: the line starts as its dotted self does, $off px off", if (arabic) off in 0..24 else off in -24..0)
                    compose.mainClock.advanceTimeBy(2_000)
                    val title = titleFrame()
                    val line = lineFrame()
                    compose.mainClock.advanceTimeBy(600)
                    val shifts = listOf(drift(title, titleFrame()), drift(line, lineFrame()))
                    assertTrue("$at: both move ${if (arabic) "right" else "left"}, $shifts px", shifts.all { if (arabic) it > 20 else it < -20 })
                }
            }
        }
    }

    @Test
    fun aFileAnotherAppOpenedScrollsItsLongTagsTooAndHoldsThemInDotsWithReduceMotion() {
        val album = "Another Album Whose Name Runs On"
        val words = "$MARQUEE_ARTIST · $album"
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell(1f) {
                CompositionLocalProvider(LocalReducedMotion provides reducedMotion) {
                    Column(Modifier.width(312.dp)) { TitleAndLinks(ui("/storage/emulated/0/Download/opened.mp3").copy(opened = song("Download/opened.mp3", artist = MARQUEE_ARTIST, album = album)), LibrarySettings(), book = null, onChapters = {}) }
                }
            }
        }
        for (reduced in listOf(false, true)) {
            reducedMotion = reduced
            settle()
            fun frame() = compose.onNodeWithText(words).captureToImage().asAndroidBitmap()
            val still = frame()
            compose.mainClock.advanceTimeBy(1_200)
            assertTrue("Reduce motion $reduced: still at 1.2 s", still.sameAs(frame()))
            compose.mainClock.advanceTimeBy(1_000)
            assertEquals("Reduce motion $reduced: still at 2.2 s", reduced, still.sameAs(frame()))
        }
        assertTrue(layoutOf(words).isLineEllipsized(0))
    }

    @Test
    fun wordsReadTheWayOfTheirFirstStrongLetterElseThePhones() {
        assertEquals(LayoutDirection.Rtl, wordsDirection(ARABIC_TITLE, LayoutDirection.Ltr))
        assertEquals(LayoutDirection.Rtl, wordsDirection("1999 $ARABIC_TITLE", LayoutDirection.Ltr))
        assertEquals(LayoutDirection.Ltr, wordsDirection(MARQUEE_TITLE, LayoutDirection.Rtl))
        assertEquals(LayoutDirection.Ltr, wordsDirection("Paper أغنية", LayoutDirection.Rtl))
        assertEquals(LayoutDirection.Ltr, wordsDirection("1999", LayoutDirection.Ltr))
        assertEquals(LayoutDirection.Rtl, wordsDirection("1999", LayoutDirection.Rtl))
        assertEquals(LayoutDirection.Ltr, wordsDirection("", LayoutDirection.Ltr))
        assertEquals(LayoutDirection.Rtl, wordsDirection("", LayoutDirection.Rtl))
    }

    @Test
    fun bothLinesHoldStillUnderTheQueueAndUnderAViewOverThePlayerAndStartOverAfter() {
        // The council (marquee r1, B1): the queue's panel and the views over the player (Full lyrics, the equalizer)
        // leave it drawn, and its title went on scrolling there. The bar's on-top test says when it is covered.
        val activity = compose.activity
        val nav = Navigator(NavState.start(DockTab.LIBRARY).show(FullScreen.Player))
        compose.mainClock.autoAdvance = false
        player(listOf(SongRef("/storage/emulated/0/Music/Made up/$LONG")), nav)
        settle()
        fun frame() = compose.onNodeWithText(LONG).captureToImage().asAndroidBitmap()
        val start = frame()
        compose.mainClock.advanceTimeBy(2_500)
        assertFalse("on top, it scrolls", start.sameAs(frame()))
        compose.runOnUiThread { nav.show(FullScreen.Equalizer) }
        settle()
        val covered = frame()
        compose.mainClock.advanceTimeBy(5_000)
        assertTrue("under the equalizer, it holds still", covered.sameAs(frame()))
        compose.runOnUiThread { nav.close(FullScreen.Equalizer) }
        settle()
        assertTrue("back on top, it starts over", start.sameAs(frame()))
        compose.mainClock.advanceTimeBy(1_200)
        assertTrue("and waits 1.5 s", start.sameAs(frame()))
        compose.mainClock.advanceTimeBy(2_000)
        assertFalse("then scrolls", start.sameAs(frame()))
        // The queue's panel takes the title from TalkBack and the eye, so where it is once the panel is down says
        // whether it went on: mid-words if it did.
        compose.onNodeWithContentDescription(activity.getString(R.string.player_queue)).performClick()
        compose.mainClock.advanceTimeBy(5_000)
        compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue("after the queue, it starts over", start.sameAs(frame()))
    }

    @Test
    fun theLibrarysCampCardIsOneRowOf64To72DpWithItsLabelSongAndButtonOnOneLineEach() {
        var taps = 0
        var scale by mutableStateOf(1f)
        val label = compose.activity.getString(R.string.camp_on_count, 2)
        compose.setContent {
            Shell(scale) {
                key(scale) {
                    Box(Modifier.width(360.dp)) {
                        CampCardRow(label, CardSong("A Made-up Song With a Rather Long Title", "The Made-up Band", null, 200_000), compose.activity.getString(R.string.camp_open), Modifier.testTag(CAMP)) { taps++ }
                    }
                }
            }
        }
        // On 4.2 r4 it took a third of the screen: a kicker, a two-line title, "0 listening" and a full-width button.
        val row = compose.onNodeWithTag(CAMP).getBoundsInRoot()
        assertTrue("the card is ${row.bottom - row.top}", row.bottom - row.top in 64.dp..72.dp)
        for (words in listOf(label, "A Made-up Song With a Rather Long Title · The Made-up Band")) {
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            assertEquals(words, 1, results.single().lineCount)
        }
        compose.onNodeWithTag(CAMP).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.camp_open)).performClick()
        compose.runOnIdle { assertEquals(2, taps) }
        scale = 1.5f
        compose.waitForIdle()
        val large = compose.onNodeWithTag(CAMP).getBoundsInRoot()
        assertTrue("at font 1.5 the card is ${large.bottom - large.top}", large.bottom - large.top <= 96.dp)
    }

    @Test
    fun aMemberIsAskedOncePerJoinToKeepTheCampsSongsTheirLastAnswerFirstWholeAtFont15() {
        // fx14: in place of fx5's one-time note. The last answer is the filled button, at the end (ConfirmDialog's order).
        runBlocking { Lyrify.settings(compose.activity).update { it.copy(camp = it.camp.copy(keep = false)) } }
        camp(member.copy(phase = CampPhase.JOINING))
        compose.setContent { Shell(1.5f) { CampAnswerSheets(rememberCampView()) } }
        val activity = compose.activity
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_keep_ask))).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(activity.getString(R.string.camp_keep_ask_text, "Kit")).assertExists()
        val keep = compose.onNodeWithText(activity.getString(R.string.camp_keep_yes)).getBoundsInRoot()
        val not = compose.onNodeWithText(activity.getString(R.string.camp_keep_no)).getBoundsInRoot()
        assertTrue("Don't keep, the last answer, comes last (the filled one)", not.top > keep.top || not.left > keep.left)
        for (words in listOf(R.string.camp_keep_yes, R.string.camp_keep_no)) {
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(activity.getString(words), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            assertTrue("${activity.getString(words)} whole on one line at font 1.5", results.single().lineCount == 1 && !results.single().isLineEllipsized(0))
        }
        compose.onNodeWithText(activity.getString(R.string.camp_keep_yes)).performClick()
        compose.waitForIdle()
        compose.waitUntil(10_000) {
            // The answer is stored on the activity's scope, handed back through the main looper (as player() waits).
            shadowOf(Looper.getMainLooper()).idle()
            HuddleGraph.camp(activity).view.value.keep == true && runBlocking { Lyrify.settings(activity).settings.first() }.camp.keep
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_keep_ask))).fetchSemanticsNodes().isEmpty() }
        // A Camp whose host keeps songs temporary asks nothing.
        camp(member.copy(state = state.copy(membersKeep = false)))
        compose.waitForIdle()
        compose.onNodeWithText(activity.getString(R.string.camp_keep_ask)).assertDoesNotExist()
    }

    @Test
    fun campSettingsLetAMemberChangeWhetherTheyKeepTheSongsOrSayPlainlyTheHostKeepsThemTemporary() {
        var allowed by mutableStateOf(true)
        var kept: Boolean? = null
        compose.setContent {
            Shell(1f) {
                CampSettingsSheet(false, who = compose.activity.getString(R.string.camp_control_host), rules = CampSettings(membersKeep = allowed), lateMs = 0, keep = true, hostName = "Kit", cleanWords = false, onRules = {}, onKeep = { kept = it }, onLate = {}, onCleanWords = {}, onLeave = {}, onEnd = {}, onDismiss = {})
            }
        }
        val activity = compose.activity
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_keep_songs))).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(activity.getString(R.string.camp_keep_songs)).performClick()
        compose.runOnIdle { assertEquals(false, kept) }
        allowed = false
        compose.waitForIdle()
        compose.onNodeWithText(activity.getString(R.string.camp_keep_songs)).assertDoesNotExist()
        compose.onNodeWithText(activity.getString(R.string.camp_keep_host_off, "Kit")).assertExists()
    }

    @Test
    fun startACampFromAFriendsMenuTicksThatFriendAloneAndTheHostsOtherChoicesStay() {
        val kit = friend.copy(id = "f-kit", name = "Kit", self = "s-kit")
        val moss = friend.copy(id = "f-moss", name = "Moss", self = "s-moss")
        var started: Pair<Set<String>, CampSettings>? = null
        compose.setContent {
            Shell(1f) {
                StartCampSheet(listOf(kit, friend, moss), emptyList(), "Paper Lantern", CampSettings(membersKeep = false), "f-auk", onDismiss = {}) { ids, rules -> started = ids to rules }
            }
        }
        val activity = compose.activity
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_invite))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(activity.getString(R.string.camp_invite_count, 2)).assertExists()
        compose.onNode(hasText(activity.getString(R.string.camp_start)) and hasClickAction()).performClick()
        // Auk and the host; "Friends can keep the songs" off, as the host last chose (fx14).
        compose.runOnIdle { assertEquals(setOf("f-auk") to CampSettings(membersKeep = false), started) }
    }

    @Test
    fun theHostChoosesWhetherFriendsCanKeepTheSongsAtTheStartAndInCampSettingsWhileItSendsThem() {
        var started: CampSettings? = null
        var changed: CampSettings? = null
        var settings by mutableStateOf(false)
        var rules by mutableStateOf(CampSettings())
        compose.setContent {
            Shell(1f) {
                if (settings) {
                    CampSettingsSheet(true, who = compose.activity.getString(R.string.camp_control_you), rules = rules, lateMs = 0, keep = true, hostName = "", cleanWords = false, onRules = { changed = it }, onKeep = {}, onLate = {}, onCleanWords = {}, onLeave = {}, onEnd = {}, onDismiss = {})
                } else {
                    StartCampSheet(listOf(friend), emptyList(), "Paper Lantern", CampSettings(membersKeep = false), null, onDismiss = {}) { _, picked -> started = picked }
                }
            }
        }
        val activity = compose.activity
        val keep = activity.getString(R.string.camp_members_keep)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(keep)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(keep).performScrollTo().performClick()
        compose.onNode(hasText(activity.getString(R.string.camp_start)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(true, started?.membersKeep) }
        // Nothing to keep while it sends nothing.
        compose.onNodeWithText(activity.getString(R.string.camp_auto_send)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(keep).assertDoesNotExist()
        settings = true
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(keep)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(keep).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(false, changed?.membersKeep) }
        rules = CampSettings(autoSend = false)
        compose.waitForIdle()
        compose.onNodeWithText(keep).assertDoesNotExist()
    }

    @Test
    fun friendsCanAddSongsShowsOnlyWhileOnlyTheHostControlsAndKeepsItsChoiceThroughEveryone() {
        var started: CampSettings? = null
        var settings by mutableStateOf(false)
        compose.setContent {
            Shell(1f) {
                if (settings) {
                    CampSettingsSheet(true, who = compose.activity.getString(R.string.camp_control_all), rules = CampSettings(control = CampControl.EVERYONE), lateMs = 0, keep = true, hostName = "", cleanWords = false, onRules = {}, onKeep = {}, onLate = {}, onCleanWords = {}, onLeave = {}, onEnd = {}, onDismiss = {})
                } else {
                    StartCampSheet(listOf(friend), emptyList(), "Paper Lantern", CampSettings(), null, onDismiss = {}) { _, picked -> started = picked }
                }
            }
        }
        val activity = compose.activity
        val add = activity.getString(R.string.camp_members_add)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(add)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(add).performScrollTo().performClick()
        // Everyone adds songs already: no switch, and Wren's choice waits for Only me.
        compose.onNodeWithText(activity.getString(R.string.camp_everyone)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(add).assertDoesNotExist()
        compose.onNode(hasText(activity.getString(R.string.camp_start)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(CampSettings(control = CampControl.EVERYONE, membersAdd = true), started) }
        settings = true
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_auto_send))).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(add).assertDoesNotExist()
    }

    @Test
    fun theHostPicksWhoCanJoinAndAnOpenCampStartsWithNoOnePicked() {
        val kit = friend.copy(id = "f-kit", name = "Kit", self = "s-kit")
        var started: Pair<Set<String>, CampSettings>? = null
        compose.setContent { Shell(1f) { StartCampSheet(listOf(kit), emptyList(), "Paper Lantern", CampSettings(), null, onDismiss = {}) { ids, rules -> started = ids to rules } } }
        val activity = compose.activity
        val free = activity.getString(R.string.camp_join_free)
        val start = hasText(activity.getString(R.string.camp_start)) and hasClickAction()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(free)).fetchSemanticsNodes().isNotEmpty() }
        // Invite only, the host's last choice: Kit is picked; with no one picked nothing starts.
        compose.onNodeWithText(activity.getString(R.string.camp_join_invite_text)).assertExists()
        compose.onNodeWithText("Kit").performClick()
        compose.onNode(start).assertIsNotEnabled()
        // Free to join: no one to pick, every friend on KJB 4.2 or newer can join.
        compose.onNodeWithText(free).performClick()
        compose.onNodeWithText(activity.getString(R.string.camp_join_free_text)).assertExists()
        compose.onNodeWithText("Kit").assertDoesNotExist()
        compose.onNode(start).performClick()
        compose.runOnIdle { assertEquals(emptySet<String>() to CampSettings(join = CampJoin.FREE), started) }
        compose.onNodeWithText(activity.getString(R.string.camp_join_ask)).performScrollTo().performClick()
        compose.onNodeWithText(activity.getString(R.string.camp_join_ask_text)).assertExists()
    }

    @Test
    fun aFriendAskingToJoinAsksTheHostToLetThemInOrNotNow() {
        camp(CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw", knocks = listOf(CampKnock("f-kit", "Kit"))))
        compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
        val activity = compose.activity
        val title = activity.getString(R.string.camp_asks_join, "Kit")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(activity.getString(R.string.camp_let_in)) and hasClickAction()).assertExists()
        compose.onNode(hasText(activity.getString(R.string.camp_not_now)) and hasClickAction()).assertExists()
        camp(CampView())
    }

    @Test
    fun aSentToYouPlayInACampSaysWhatWasLeftOutAndClearsNewOnlyOnceTheSheetLetsItPlay() {
        // Cancel says nothing and keeps New; Play just for me says the note and clears New.
        cardsPlayed(member.copy(keep = true)) { play, note ->
            val written = HuddleGraph.huddle(compose.activity).cardsWritten.value
            play()
            sheetShows()
            assertEquals(note, PlayerGraph.connection(compose.activity).campPick.value?.note)
            compose.onNodeWithText(compose.activity.getString(R.string.remove_cancel)).performClick()
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(PlayerGraph.connection(compose.activity).campPick.value)
            assertNull(toasts.current)
            assertEquals(written, HuddleGraph.huddle(compose.activity).cardsWritten.value)
            play()
            sheetShows()
            compose.onNodeWithText(compose.activity.getString(R.string.camp_just_me)).performClick()
            saidAndOpenedOnce(note, written)
        }
    }

    @Test
    fun aSentToYouPlayLeftWaitingWhenThisPhoneIsOutOfTheCampPlaysAndSaysItsNoteOnce() {
        // The sheet's own play once this phone is out of the Camp, the way Play just for me's step
        // out may go, outlives the sheet it closes.
        cardsPlayed(member.copy(keep = true)) { play, note ->
            val written = HuddleGraph.huddle(compose.activity).cardsWritten.value
            play()
            sheetShows()
            camp(member.copy(keep = true, phase = CampPhase.STEPPED_OUT, away = StepOut.OWN))
            saidAndOpenedOnce(note, written)
            assertNull(PlayerGraph.connection(compose.activity).campPick.value)
        }
    }

    @Test
    fun aSentToYouPlayOutOfACampClearsNewAndSaysItsNoteAtOnce() {
        cardsPlayed(CampView()) { play, note ->
            val written = HuddleGraph.huddle(compose.activity).cardsWritten.value
            play()
            saidAndOpenedOnce(note, written)
        }
    }

    @Test
    fun theHostLetsAMemberOn43ControlFromWhoIsInTheCampAndTakesItBack() {
        val people = listOf(
            CampFace("Wren", "s-wren", you = true, host = true, away = false),
            CampFace("Kit", "f-kit", you = false, host = false, away = false, controls = true, canControl = true),
            CampFace("Moss", "f-moss", you = false, host = false, away = false, canControl = true),
            CampFace("Rook", "f-rook", you = false, host = false, away = false),
        )
        val asked = mutableListOf<Pair<String, Boolean>>()
        var hosting by mutableStateOf(true)
        compose.setContent { Shell(1f) { CampMembersSheet(people, getting = false, onControl = if (hosting) { face, on -> asked += face.key to on } else null, onDismiss = {}) } }
        val activity = compose.activity
        val let = activity.getString(R.string.camp_let_control)
        val back = activity.getString(R.string.camp_take_control)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(let)).fetchSemanticsNodes().isNotEmpty() }
        // Kit controls (every phone says so); Moss can be let; Rook's KJB (4.2) cannot, so no button.
        compose.onNodeWithText("${activity.getString(R.string.camp_listening)} · ${activity.getString(R.string.camp_member_controls)}", useUnmergedTree = true).assertExists()
        assertEquals(1, compose.onAllNodes(hasText(let) and hasClickAction()).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodes(hasText(back) and hasClickAction()).fetchSemanticsNodes().size)
        compose.onNode(hasText(let) and hasClickAction()).performClick()
        compose.onNode(hasText(back) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf("f-moss" to true, "f-kit" to false), asked) }
        // A member's phone lists who controls, with nothing to tap.
        hosting = false
        compose.waitForIdle()
        compose.onNode(hasText(let) and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun theHostInvitesAFriendFromWhoIsInTheCampAndAMemberCannot() {
        camp(hosting)
        var sheet by mutableStateOf<CampSheet?>(CampSheet.Members)
        compose.setContent { Shell(1f) { CampSheetsHost(sheet) { sheet = it } } }
        val activity = compose.activity
        val invite = hasText(activity.getString(R.string.camp_invite_friend)) and hasClickAction()
        compose.waitUntil(10_000) { compose.onAllNodes(invite).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(invite).performClick()
        compose.runOnIdle { assertEquals(CampSheet.Invite, sheet) }
        // A member's Who's in the Camp, even one who controls, has no invite.
        camp(member.copy(state = state.copy(control = CampControl.EVERYONE)))
        sheet = CampSheet.Members
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_members))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(activity.getString(R.string.camp_invite_friend)).assertDoesNotExist()
        camp(CampView())
    }

    @Test
    fun aMemberAsksAHostOn46ToInviteFriendsFromWhoIsInTheCampOnlyInAnInviteOnlyCamp() {
        // F1: a member's Invite a friend asks the host; a host before 4.6 or an open Camp shows none.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.BRING_LEVEL)
        // A self as the wire carries it: a BRING names one.
        val moss = friend.copy(id = "f-moss", name = "Moss", self = "bW9zcy1zZWxmLTEyMzQ1Ng", level = Messages.CAMP_LEVEL)
        val rook = friend.copy(id = "f-rook", name = "Rook", self = "s-rook", level = Messages.LYRICS_LEVEL)
        var sheet by mutableStateOf<CampSheet?>(CampSheet.Members)
        inTheAppsCamp(listOf(kit, friend, moss, rook)) {
            val now = state.copy(campId = CAMP_ID, serverMs = System.currentTimeMillis())
            camp(member.copy(campId = CAMP_ID, state = now))
            compose.setContent { Shell(1f) { CampSheetsHost(sheet) { sheet = it } } }
            val invite = hasText(activity.getString(R.string.camp_invite_friend)) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(invite).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(invite).performClick()
            compose.runOnIdle { assertEquals(CampSheet.Invite, sheet) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_ask_invite_title, "Kit"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(activity.getString(R.string.camp_ask_invite_text, "Kit")).assertExists()
            // Auk is in the Camp and Rook's KJB cannot join: Moss alone.
            compose.onNodeWithText("Auk").assertDoesNotExist()
            compose.onNodeWithText("Rook").assertDoesNotExist()
            compose.onNodeWithText("Moss").performClick()
            compose.onNode(hasText(activity.getString(R.string.camp_ask_invite_button)) and hasClickAction()).performClick()
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                sentTo(kit).any { it is Message.CampSignal && it.type == CampSignalType.BRING && it.who == moss.self }
            }
            // Asked shows once the host acks it, never on the send alone.
            compose.runOnIdle { assertNotEquals(activity.getString(R.string.camp_bring_asked, "Kit"), toasts.current?.toast?.text) }
            for (view in listOf(member.copy(campId = CAMP_ID, state = now.copy(join = CampJoin.ASK)), member.copy(campId = CAMP_ID, state = now, hostId = "f-moss", hostName = "Moss"))) {
                camp(view)
                sheet = CampSheet.Members
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_members))).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(activity.getString(R.string.camp_invite_friend)).assertDoesNotExist()
            }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun theMembersInviteSheetAsksTheHostWholeAt320AndFont15BothWays() {
        // F1: its own words, the friends asked for apart as Asked, the room left ticked at most.
        val moss = friend.copy(id = "f-moss", name = "Moss", self = "s-moss")
        val juniper = friend.copy(id = "f-juniper", name = "Juniper Bramblewood-Ashcombe", self = "s-juniper")
        val linnet = friend.copy(id = "f-linnet", name = "Linnet", self = "s-linnet")
        var asked: List<String>? = null
        var direction by mutableStateOf(LayoutDirection.Ltr)
        val activity = compose.activity
        compose.setContent {
            Shell(1.5f) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    InviteCampSheet(
                        listOf(moss, juniper),
                        listOf(linnet),
                        room = 1,
                        title = stringResource(R.string.camp_ask_invite_title, "Kit"),
                        text = stringResource(R.string.camp_ask_invite_text, "Kit"),
                        everyone = stringResource(R.string.camp_ask_invite_everyone),
                        full = stringResource(R.string.camp_ask_invite_full),
                        group = stringResource(R.string.camp_ask_invite_group),
                        button = stringResource(R.string.camp_ask_invite_button),
                        onDismiss = {},
                    ) { asked = it }
                }
            }
        }
        val title = activity.getString(R.string.camp_ask_invite_title, "Kit")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        val width = 320.dp
        for (rtl in listOf(false, true)) {
            direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            compose.waitForIdle()
            for (words in listOf(title, activity.getString(R.string.camp_ask_invite_text, "Kit"), activity.getString(R.string.camp_ask_invite_group), activity.getString(R.string.camp_ask_invite_button), juniper.name)) {
                val at = compose.onNodeWithText(words, useUnmergedTree = true).getBoundsInRoot()
                assertTrue("right to left $rtl: $words at $at", at.left >= 0.dp && at.right <= width)
                val results = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
                assertTrue("right to left $rtl: $words whole at font 1.5", (0 until results.single().lineCount).none { results.single().isLineEllipsized(it) })
            }
            val heading = compose.onNodeWithText(title).getBoundsInRoot()
            assertTrue("right to left $rtl: the title starts at its side, $heading", if (rtl) heading.right > width / 2 else heading.left < width / 2)
        }
        compose.onNode(hasText("Linnet") and hasClickAction()).assertDoesNotExist()
        compose.onNodeWithText("Moss").performClick()
        compose.onNodeWithText(juniper.name).performClick()
        compose.onNode(hasText(activity.getString(R.string.camp_ask_invite_button)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf("f-moss"), asked) }
    }

    @Test
    fun aMemberWhoseAsksAreUsedUpIsToldTheHostCanStillBringMoreAndOnlyAFullCampSaysItIsFull() {
        // Council r1 (F1): five asks heard leave no room in a Camp that is not full.
        val activity = compose.activity
        inTheAppsCamp(listOf(friend.copy(id = "f-moss", name = "Moss", self = "s-moss"))) {
            val now = state.copy(campId = CAMP_ID, serverMs = System.currentTimeMillis())
            val asked = member.copy(campId = CAMP_ID, state = now, brought = List(Messages.CAMP_BRINGS_MAX) { "s-asked-$it" }.toSet())
            camp(asked)
            // Coming into its Camp ends a member's asks from before (F1): the five put back once that is done.
            compose.waitUntil(10_000) { HuddleGraph.camp(activity).view.value.brought.isEmpty() }
            camp(asked)
            compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.Invite) {} } }
            val used = activity.getString(R.string.camp_ask_invite_used, Messages.CAMP_BRINGS_MAX)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(used)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(activity.getString(R.string.camp_ask_invite_full)).assertDoesNotExist()
            val nine = listOf("Auk", "Rook", "Juniper", "Bramble", "Fennel", "Quill", "Sable", "Thistle", "Moss").map { CampMember(it, CampMemberState.LISTENING, "s-${it.lowercase()}") }
            camp(asked.copy(state = now.copy(members = nine)))
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_ask_invite_full))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(used).assertDoesNotExist()
        }
    }

    @Test
    fun anInviteOnAMembersAskThatCannotGoSaysTheCampIsFullOnlyWhenItIs() {
        // Council r1 (F1): the host's Invite sent nothing; a full Camp says so, any other Try again.
        val activity = compose.activity
        val title = activity.getString(R.string.camp_wants_invite, "Kit", "Moss")
        val nine = listOf("Auk", "Rook", "Juniper", "Bramble", "Fennel", "Quill", "Sable", "Thistle", "Linnet").map { CampMember(it, CampMemberState.LISTENING, "s-${it.lowercase()}") }
        compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
        for ((members, words) in listOf(nine to R.string.camp_invite_full, state.members to R.string.camp_not_invited)) {
            camp(CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw", state = state.copy(members = members), brings = listOf(CampBring("f-kit", "Kit", "f-moss", "Moss"))))
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(activity.getString(R.string.camp_invite)) and hasClickAction()).performClick()
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == activity.getString(words)
            }
        }
        camp(CampView())
    }

    @Test
    fun aMembersAskToInviteAsksTheHostToInviteOrNotNowAfterTheKnocks() {
        // F1: Friends can invite off, the host chooses; a friend asking to join comes first.
        val activity = compose.activity
        val bring = CampBring("f-kit", "Kit", "f-moss", "Moss")
        camp(CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw", knocks = listOf(CampKnock("f-auk", "Auk")), brings = listOf(bring)))
        compose.setContent { Shell(1.5f) { CampAnswerSheets(rememberCampView()) } }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_asks_join, "Auk"))).fetchSemanticsNodes().isNotEmpty() }
        camp(CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw", brings = listOf(bring)))
        val title = activity.getString(R.string.camp_wants_invite, "Kit", "Moss")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(activity.getString(R.string.camp_asks_join_text)).assertExists()
        compose.onNode(hasText(activity.getString(R.string.camp_invite)) and hasClickAction()).assertExists()
        compose.onNode(hasText(activity.getString(R.string.camp_not_now)) and hasClickAction()).assertExists()
        // A member's phone answers none.
        camp(member.copy(brings = listOf(bring)))
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isEmpty() }
        camp(CampView())
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun aMembersRowOffersAddFriendWhereTheDrinkSitsWholeAt320AndFont15BothWaysAsAButtonOfItsOwn() {
        // F2 (design 3.1 step 1, 4.1): Add friend, then Requested (nothing to tap) or Accept, as campMeet ranks the row.
        val activity = compose.activity
        var direction by mutableStateOf(LayoutDirection.Ltr)
        var meet by mutableStateOf<MeetState?>(MeetState.ADD)
        val tapped = mutableListOf<Pair<String, MeetState?>>()
        compose.setContent {
            Shell(1.5f) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    CampMembersSheet(
                        listOf(
                            CampFace("Kit", "f-kit", you = false, host = true, away = false),
                            CampFace("Auk", "s-auk", you = false, host = false, away = false, meet = meet),
                            CampFace("Wren", "s-wren", you = true, host = false, away = false),
                        ),
                        getting = false,
                        onDrink = {},
                        onAddFriend = { tapped += it.key to it.meet },
                        onDismiss = {},
                    )
                }
            }
        }
        val add = activity.getString(R.string.camp_add_friend)
        val listening = activity.getString(R.string.camp_listening)
        val width = 320.dp
        for (rtl in listOf(false, true)) {
            direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            compose.waitForIdle()
            compose.onNode(hasText(add) and hasClickAction()).assertExists()
            val button = compose.onNode(hasText(add) and hasClickAction()).getBoundsInRoot()
            val name = compose.onNodeWithText("Auk", useUnmergedTree = true).getBoundsInRoot()
            val drink = compose.onNode(hasText(activity.getString(R.string.camp_drink)) and hasClickAction()).getBoundsInRoot()
            val at = "right to left $rtl: Add friend at $button, Auk at $name, the drink at $drink"
            assertTrue(at, button.left >= 0.dp && button.right <= width)
            assertTrue(at, if (rtl) button.right <= name.left else button.left >= name.right)
            assertEquals("$at: at the row's end, where the drink sits", (if (rtl) drink.left else drink.right).value, (if (rtl) button.left else button.right).value, 1f)
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(add, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            assertTrue("right to left $rtl: Add friend whole at font 1.5", (0 until results.single().lineCount).none { results.single().isLineEllipsized(it) })
        }
        // TalkBack reads the row as one (Auk, Listening) and Add friend apart, as a button of its own.
        compose.onNode(hasText("Auk") and hasText(listening)).assertExists()
        compose.onNode(hasText("Auk") and hasText(add)).assertDoesNotExist()
        compose.onNode(hasText(add) and hasClickAction()).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        assertEquals("never on the host's row or your own", 1, compose.onAllNodes(hasText(add)).fetchSemanticsNodes().size)
        meet = MeetState.REQUESTED
        compose.waitForIdle()
        compose.onNodeWithText(activity.getString(R.string.camp_requested)).assertIsNotEnabled().performClick()
        meet = MeetState.ACCEPT
        compose.waitForIdle()
        compose.onNode(hasText(activity.getString(R.string.camp_request_accept)) and hasClickAction()).performClick()
        meet = null
        compose.waitForIdle()
        for (words in listOf(add, activity.getString(R.string.camp_requested), activity.getString(R.string.camp_request_accept))) compose.onNodeWithText(words).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("s-auk" to MeetState.ADD, "s-auk" to MeetState.ACCEPT), tapped) }
    }

    @Test
    fun aMembersRowShowsAddFriendWithAHostOn47AndItsAcceptOpensTheirRequestAgainOnceDeclined() {
        // F2 (design 3.1 step 7): Decline or a swipe keeps the request behind its row's Accept.
        val activity = compose.activity
        val kit = friend.copy(id = "f-kit", name = "Kit", self = "s-kit", level = Messages.MEET_LEVEL)
        val members = state.copy(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk", meets = true)))
        var sheet by mutableStateOf<CampSheet?>(CampSheet.Members)
        inTheAppsCamp(listOf(kit)) {
            camp(member.copy(state = members))
            compose.setContent { Shell(1f) { CampSheetsHost(sheet) { sheet = it } } }
            val add = hasText(activity.getString(R.string.camp_add_friend)) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(add).fetchSemanticsNodes().isNotEmpty() }
            camp(member.copy(state = members, meets = listOf(CampMeet("s-auk", "Auk", "code-1", declined = true))))
            compose.onNode(hasText(activity.getString(R.string.camp_request_accept)) and hasClickAction()).performClick()
            compose.runOnIdle { assertEquals(CampSheet.Request("s-auk", "Auk"), sheet) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_wants_friends, "Auk"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(activity.getString(R.string.camp_request_accept)) and hasClickAction()).assertExists()
            compose.onNode(hasText(activity.getString(R.string.camp_decline)) and hasClickAction()).assertExists()
            compose.onNode(hasText(activity.getString(R.string.camp_stop_requests, "Auk")) and hasClickAction()).assertExists()
        }
    }

    @Test
    fun aMembersAddFriendTapMakesTheRequestThroughTheAppsCampAndTheRowReadsRequested() {
        // F2 (design 3.1 steps 1 to 3): the tap goes to Camp.addFriend, which asks campMeet again; the row reads the request made.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.MEET_LEVEL)
        val members = state.copy(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk", meets = true)))
        inTheAppsCamp(listOf(kit)) {
            camp(member.copy(state = members))
            compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.Members) {} } }
            val add = hasText(activity.getString(R.string.camp_add_friend)) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(add).fetchSemanticsNodes().isNotEmpty() }
            creating = CompletableDeferred()
            compose.onNode(add).performClick()
            val requested = activity.getString(R.string.camp_requested)
            // From the tap, while the request is still being made: a second tap finds nothing to press (council r2).
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(requested)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(requested).assertIsNotEnabled()
            compose.onNode(add).assertDoesNotExist()
            creating.complete(Unit)
            compose.waitUntil(10_000) { runBlocking { withTimeout(10.seconds) { HuddleGraph.huddle(activity).state.first() } }.invites.isNotEmpty() }
            compose.onNodeWithText(requested).assertIsNotEnabled()
            assertEquals(listOf("s-auk" to "camp-1"), runBlocking { withTimeout(10.seconds) { HuddleGraph.huddle(activity).state.first() } }.invites.map { it.forSelf to it.campId })
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun aFriendRequestOffersDeclineAcceptAndStopWrappingWholeAt320AndFont15AndASwipeKeepsItBehindItsRow() {
        // F2 (design 3.1 steps 4 and 7): after the brings, the first one first; a swipe is Decline and nothing goes.
        val activity = compose.activity
        val name = "Auk Wren Kit Wren"
        val members = state.copy(members = listOf(CampMember(name, CampMemberState.LISTENING, "s-auk", meets = true)))
        val camp = HuddleGraph.camp(activity)
        // Kept songs answered: no keep question first.
        camp(member.copy(state = members, keep = true, meets = listOf(CampMeet("s-auk", name, "code-1"))))
        compose.setContent { Shell(1.5f) { CampAnswerSheets(rememberCampView()) } }
        val title = activity.getString(R.string.camp_wants_friends, name)
        val stop = activity.getString(R.string.camp_stop_requests, name)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(activity.getString(R.string.camp_wants_friends_text)).assertExists()
        compose.onNode(hasText(activity.getString(R.string.camp_decline)) and hasClickAction()).assertExists()
        compose.onNode(hasText(activity.getString(R.string.camp_request_accept)) and hasClickAction()).assertExists()
        compose.onNode(hasText(stop) and hasClickAction()).assertExists()
        for (words in listOf(title, stop)) {
            val at = compose.onNodeWithText(words, useUnmergedTree = true).getBoundsInRoot()
            assertTrue("$words at $at", at.left >= 0.dp && at.right <= 320.dp)
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            assertTrue("$words whole at font 1.5", (0 until results.single().lineCount).none { results.single().isLineEllipsized(it) })
            if (words == stop) assertEquals("Stop wraps", 2, results.single().lineCount)
        }
        camp(member.copy(state = members, keep = true, meets = listOf(CampMeet("s-auk", name, "code-1", also = true))))
        val also = activity.getString(R.string.camp_also_asked, name)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(also)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(also).performTouchInput { swipeDown(startY = centerY, endY = centerY + 1_500f, durationMillis = 150) }
        compose.waitUntil(10_000) { camp.view.value.meets.singleOrNull()?.declined == true }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(also)).fetchSemanticsNodes().isEmpty() }
        assertEquals("the row keeps reading Accept", MeetState.ACCEPT, campFaces(camp.view.value, HuddleState())[1].meet)
        camp(CampView())
    }

    @Test
    fun aFriendRequestThatWentWhileOpenSaysWhyWithCloseAloneAndAcceptPutsItAway() {
        // F2 (design 1.4, 3.1 step 5): the sender left or it ended; its row read again takes Accept away too (council r1 P3-6).
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val asked = member.copy(state = state.copy(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk", meets = true))), keep = true, meets = listOf(CampMeet("s-auk", "Auk", "code-1")))
        val title = activity.getString(R.string.camp_wants_friends, "Auk")
        val answers = listOf(R.string.camp_decline, R.string.camp_request_accept).map(activity::getString) + activity.getString(R.string.camp_stop_requests, "Auk")
        compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
        for ((gone, line) in listOf(
            asked.copy(state = state.copy(members = emptyList()), meets = emptyList()) to activity.getString(R.string.camp_request_left, "Auk"),
            asked.copy(meets = emptyList()) to activity.getString(R.string.camp_request_ended),
            // Held behind a request of this phone's to Auk (R-CROSS): its row reads Requested.
            asked.copy(meets = listOf(CampMeet("s-auk", "Auk", "code-1", held = true))) to activity.getString(R.string.camp_request_ended),
        )) {
            camp(asked)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
            camp(gone)
            compose.onNodeWithText(line).assertExists()
            compose.onNodeWithText(title).assertExists()
            for (words in answers) compose.onNodeWithText(words).assertDoesNotExist()
            compose.onNode(hasText(activity.getString(R.string.insights_close)) and hasClickAction()).performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isEmpty() }
        }
        // Accept puts it away, then accepts: a code that does not open ended it.
        camp(asked)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(answers[1]) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(answers[1]) and hasClickAction()).performClick()
        compose.waitUntil(10_000) { camp.view.value.meets.isEmpty() }
        compose.onNodeWithText(title).assertDoesNotExist()
        camp(CampView())
    }

    @Test
    fun aFriendRequestFromOneWhoBecameAFriendAnotherWaySaysTheyAreFriendsNow() {
        // F2 (council r2): their link or a sync made the two friends while the request was open.
        val activity = compose.activity
        val auk = Friend("f-auk", "Auk", "o-auk", "i-auk", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-auk", addedAt = 1, self = "s-auk", level = Messages.MEET_LEVEL)
        inTheAppsCamp(listOf(auk)) {
            camp(member.copy(state = state.copy(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk", meets = true))), keep = true, meets = listOf(CampMeet("s-auk", "Auk", "code-1"))))
            compose.setContent { Shell(1f) { CampRequestSheet("s-auk", "Auk") {} } }
            val friends = activity.getString(R.string.huddle_joined, "Auk")
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(friends)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(activity.getString(R.string.camp_request_accept)).assertDoesNotExist()
        }
    }

    @Test
    fun theAppsCampSaysEachFriendRequestMomentInItsOwnWordsAndStopsUndoTakesThemOffTheStopList() {
        // F2 (design 3.1 step 8, 4.2): none of them is left unsaid.
        val activity = compose.activity
        val huddle = HuddleGraph.huddle(activity)
        @Suppress("UNCHECKED_CAST")
        val saying = Camp::class.java.getDeclaredField("_said").apply { isAccessible = true }.get(HuddleGraph.camp(activity)) as MutableSharedFlow<CampSaid>
        inTheAppsCamp {
            compose.setContent { Shell(1f) { CampHost() } }
            compose.waitForIdle()
            for ((said, words) in listOf(
                CampSaid.RequestSent("Auk") to activity.getString(R.string.camp_request_sent, "Auk"),
                CampSaid.RequestTaken to activity.getString(R.string.camp_request_taken),
                CampSaid.RequestLeft("Auk") to activity.getString(R.string.camp_request_left, "Auk"),
                CampSaid.RequestEnded to activity.getString(R.string.camp_request_ended),
                CampSaid.Friends("Auk") to activity.getString(R.string.huddle_joined, "Auk"),
                CampSaid.NoAnswer to activity.getString(R.string.huddle_no_answer),
                CampSaid.RequestsFull to activity.getString(R.string.camp_requests_full, Camp.REQUESTS_MAX),
            )) {
                assertTrue(saying.tryEmit(said))
                compose.waitUntil(5_000) { toasts.current?.toast?.text == words }
            }
            // Stop requests from Auk on their request's sheet: on this phone's stop list, the request gone, and Undo.
            camp(member.copy(state = state.copy(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk", meets = true))), keep = true, meets = listOf(CampMeet("s-auk", "Auk", "code-1"))))
            val stop = hasText(activity.getString(R.string.camp_stop_requests, "Auk")) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(stop).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(stop).performClick()
            compose.waitUntil(5_000) {
                // The stop list's write runs its change on the sheet's scope, the main thread.
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == activity.getString(R.string.camp_requests_stopped, "Auk")
            }
            assertEquals(listOf("s-auk"), runBlocking { huddle.state.first() }.stopped)
            assertEquals(emptyList<CampMeet>(), HuddleGraph.camp(activity).view.value.meets)
            assertEquals(activity.getString(R.string.player_undo), toasts.current?.toast?.action)
            toasts.current?.dismiss(acted = true)
            compose.waitUntil(5_000) { runBlocking { huddle.state.first() }.stopped.isEmpty() }
        }
    }

    @Test
    fun friendsCanInviteIsTheHostsSwitchOnlyWhileTheCampIsInviteOnly() {
        // F1: after who can join, whoever controls, at the start and while the Camp runs; an open Camp invites everyone already.
        val activity = compose.activity
        val kit = friend.copy(id = "f-kit", name = "Kit", self = "s-kit")
        val row = activity.getString(R.string.camp_members_invite)
        var started: CampSettings? = null
        var start by mutableStateOf(true)
        var rules by mutableStateOf(CampSettings())
        compose.setContent {
            Shell(1f) {
                if (start) {
                    StartCampSheet(listOf(kit), emptyList(), "Paper Lantern", CampSettings(), null, onDismiss = {}) { _, picked -> started = picked }
                } else {
                    CampSettingsSheet(true, who = activity.getString(R.string.camp_control_you), rules = rules, lateMs = 0, keep = true, hostName = "", cleanWords = false, onRules = { rules = it }, onKeep = {}, onLate = {}, onCleanWords = {}, onLeave = {}, onEnd = {}, onDismiss = {})
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(row)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(activity.getString(R.string.camp_members_invite_text)).assertExists()
        val above = { compose.onNodeWithText(row).fetchSemanticsNode().boundsInRoot.top < compose.onNodeWithText(activity.getString(R.string.camp_who_controls)).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(above())
        compose.onNodeWithText(row).performScrollTo().performClick()
        compose.onNode(hasText(activity.getString(R.string.camp_start)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(CampSettings(membersInvite = true), started) }
        compose.onNodeWithText(activity.getString(R.string.camp_join_ask)).performScrollTo().performClick()
        compose.onNodeWithText(row).assertDoesNotExist()
        start = false
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(row)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(above())
        compose.onNodeWithText(row).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(CampSettings(membersInvite = true), rules) }
        rules = rules.copy(control = CampControl.EVERYONE)
        compose.waitForIdle()
        compose.onNodeWithText(row).assertExists()
        rules = rules.copy(join = CampJoin.FREE)
        compose.waitForIdle()
        compose.onNodeWithText(row).assertDoesNotExist()
    }

    @Test
    fun theInvitePickerTicksFriendsUpToTheRoomLeftAndShowsFriendsWithAnInviteAsInvited() {
        val kit = friend.copy(id = "f-kit", name = "Kit", self = "s-kit")
        val moss = friend.copy(id = "f-moss", name = "Moss", self = "s-moss")
        val juniper = friend.copy(id = "f-juniper", name = "Juniper", self = "s-juniper")
        var invited: List<String>? = null
        compose.setContent { Shell(1f) { InviteCampSheet(listOf(kit, moss), listOf(juniper), room = 1, onDismiss = {}) { invited = it } } }
        val activity = compose.activity
        val send = hasText(activity.getString(R.string.camp_invite)) and hasClickAction()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Kit")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(send).assertIsNotEnabled()
        // Juniper has an invite: shown as Invited, nothing to tick.
        compose.onNodeWithText(activity.getString(R.string.camp_invited)).assertExists()
        compose.onNode(hasText("Juniper") and hasClickAction()).assertDoesNotExist()
        // Room for one more: Moss stays unticked after Kit.
        compose.onNodeWithText("Kit").performClick()
        compose.onNodeWithText("Moss").performClick()
        compose.onNode(send).performClick()
        compose.runOnIdle { assertEquals(listOf("f-kit"), invited) }
    }

    @Test
    fun theCampQueueSaysWhoControlsIt() {
        val activity = compose.activity
        val juniperControls = state.copy(members = listOf(CampMember("Juniper", CampMemberState.LISTENING, "s-juniper", controls = true), CampMember("Moss", CampMemberState.LISTENING, "s-moss")))
        camp(member.copy(state = juniperControls))
        compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.Queue) {} } }
        val shared = activity.getString(R.string.camp_queue_with, ListFormatter.getInstance().format(listOf(member.hostName, "Juniper")))
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(shared)).fetchSemanticsNodes().isNotEmpty() }
        // No one but the host: as before.
        camp(member.copy(state = state.copy(members = listOf(CampMember("Moss", CampMemberState.LISTENING, "s-moss")))))
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_queue_host, member.hostName))).fetchSemanticsNodes().isNotEmpty() }
        // Everyone controls: so says the host's queue too (Grok review).
        camp(hosting.copy(state = juniperControls.copy(control = CampControl.EVERYONE)))
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_queue_all))).fetchSemanticsNodes().isNotEmpty() }
        camp(CampView())
    }
}

/** Temporary copies, the reaction picker, and the Camp queue's rows. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
internal class CampPlayerReactionsTest : CampPlayerFixtures() {
    @Test
    fun aMembersHeartOnATemporaryCopyAsksToSaveItAndLovesTheSavedSongOnceItIsHere() {
        // fx14: the host lets members keep songs; this one said Don't keep, so the song came as a temporary copy.
        temporary("file-9", "h-lantern")
        camp(member)
        val playing = "${SongFiles.SCHEME}://file-9"
        var more: SongRef? = null
        compose.setContent { Shell(1f) { CampRow(rememberCampView(), ui(playing), onQueue = {}, onLibrary = {}, onMore = { more = it }, onEnd = {}) } }
        val activity = compose.activity
        val ask = activity.getString(R.string.camp_save_ask)
        assertEquals("the heart and More", 2, compose.onAllNodes(hasContentDescription(ask) and hasClickAction()).fetchSemanticsNodes().size)
        compose.onAllNodes(hasContentDescription(ask)).onFirst().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(ask)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(activity.getString(R.string.camp_save)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(ask)).fetchSemanticsNodes().isEmpty() }
        // It goes on downloading as a kept Camp song: the heart waits meanwhile, as for any (fx5).
        compose.waitUntil(10_000) {
            // Save runs on the activity's scope, handed back through the main looper (as player() waits).
            shadowOf(Looper.getMainLooper()).idle()
            HuddleGraph.files(activity).incoming.value["file-9"]?.temporary == false
        }
        compose.onAllNodes(hasContentDescription(activity.getString(R.string.camp_wait_download))).onFirst().assertExists()
        val file = HuddleGraph.files(activity).incoming.value.getValue("file-9").file
        assertFalse(runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == saved })
        // Saved: the love the tap asked for lands on the saved song, never the temporary address.
        incoming(mapOf("file-9" to IncomingFile("file-9", null, lantern, file, FileStage.SAVED, saved = saved)))
        compose.waitUntil(10_000) { runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == saved } }
        assertFalse(runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == playing })
        compose.runOnIdle { assertNull("the heart's Save opens no More", more) }
    }

    @Test
    fun theSaveQuestionGoesWhenTheCampMovesToAnotherSong() {
        // Grok review of fx14: it stayed up and its Save acted on whatever played then.
        temporary("file-9", "h-lantern")
        camp(member)
        var playing by mutableStateOf("${SongFiles.SCHEME}://file-9")
        compose.setContent { Shell(1f) { CampRow(rememberCampView(), ui(playing), onQueue = {}, onLibrary = {}, onMore = {}, onEnd = {}) } }
        val ask = compose.activity.getString(R.string.camp_save_ask)
        compose.onAllNodes(hasContentDescription(ask)).onFirst().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(ask)).fetchSemanticsNodes().size == 1 }
        playing = "${SongFiles.SCHEME}://file-8"
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(ask)).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun aMembersMoreOnATemporaryCopyAsksToSaveItAndOpensOnTheSavedSong() {
        temporary("file-9", "h-lantern")
        camp(member)
        var more: SongRef? = null
        compose.setContent { Shell(1f) { CampRow(rememberCampView(), ui("${SongFiles.SCHEME}://file-9"), onQueue = {}, onLibrary = {}, onMore = { more = it }, onEnd = {}) } }
        val activity = compose.activity
        val ask = activity.getString(R.string.camp_save_ask)
        compose.onAllNodes(hasContentDescription(ask))[1].performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(ask)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(activity.getString(R.string.camp_save)).performClick()
        compose.waitUntil(10_000) {
            // Save runs on the activity's scope, handed back through the main looper (as player() waits).
            shadowOf(Looper.getMainLooper()).idle()
            HuddleGraph.files(activity).incoming.value["file-9"]?.temporary == false
        }
        compose.runOnIdle { assertNull("nothing till it is saved", more) }
        val file = HuddleGraph.files(activity).incoming.value.getValue("file-9").file
        incoming(mapOf("file-9" to IncomingFile("file-9", null, lantern, file, FileStage.SAVED, saved = saved)))
        compose.waitUntil(10_000) { more?.path == saved }
    }

    @Test
    fun aMembersHeartOnATemporaryCopyTheHostKeepsTemporarySaysWhyAndKeepsNothing() {
        temporary("file-9", "h-lantern")
        camp(member.copy(state = state.copy(membersKeep = false)))
        val playing = "${SongFiles.SCHEME}://file-9"
        compose.setContent { Shell(1f) { CampRow(rememberCampView(), ui(playing), onQueue = {}, onLibrary = {}, onMore = { error("nothing to open") }, onEnd = {}) } }
        val activity = compose.activity
        val why = activity.getString(R.string.camp_temp_host)
        assertEquals("the heart and More", 2, compose.onAllNodes(hasContentDescription(why) and hasClickAction()).fetchSemanticsNodes().size)
        compose.onAllNodes(hasContentDescription(why)).onFirst().performClick()
        compose.waitUntil(5_000) { toasts.current?.toast?.text == why }
        compose.onNodeWithText(activity.getString(R.string.camp_save_ask)).assertDoesNotExist()
        assertFalse(runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == playing })
    }

    @Test
    fun theTemporaryCopysPillIsWholeBesideTheHostsFaceAt360DpAndFont15() {
        compose.setContent {
            Shell(1.5f) {
                Box(Modifier.width(360.dp)) {
                    CampBand(compose.activity.getString(R.string.camp_with, "Kit"), CampSync.Temporary, compose.activity.getString(R.string.camp_control_host), "Kit", listOf(CampFace("Kit", "f-kit", you = false, host = true, away = false)), onClose = {}, onSettings = {}, onMembers = {})
                }
            }
        }
        val words = compose.activity.getString(R.string.camp_sync_temporary)
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        assertFalse("\"$words\" is cut", results.single().isLineEllipsized(0))
    }

    @Test
    fun reactionsFloatTheNewest12OverTheCoverNeverOverAButtonStillWithAnimationsRemovedThePickerIsSixAndMoreThenTwoRowsOfSixAndATapOutsideItClosesIt() {
        // Grok's review of rx1: the 13th at once was dropped, not the oldest; the six were 44 dp, narrower at 360 dp. The lead
        // on its render: bubbles rose through the open six and hid one; none may cover a button.
        var reduced by mutableStateOf(false)
        var flips = 0
        val camp = HuddleGraph.camp(compose.activity)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell(1f) {
                CompositionLocalProvider(LocalReducedMotion provides reduced) {
                    // The cover on a 360 dp phone: the player's 24 dp each side.
                    CoverAndPicker(312.dp) { Box(Modifier.fillMaxSize().clickable { flips++ }) }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        fun react(n: Int) {
            camp.putReaction(CampReaction("cmVhY3Qtb25lLTEyMzQ1N${'A' + n}", Messages.CAMP_REACTIONS[n % Messages.CAMP_REACTIONS.size], 0))
            compose.waitForIdle()
            compose.mainClock.advanceTimeByFrame()
        }
        fun bubbles() = compose.onAllNodesWithTag(CAMP_REACTION_TAG, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        fun button(words: Int) = compose.onNodeWithContentDescription(compose.activity.getString(words)).fetchSemanticsNode().boundsInRoot
        // Every tenth of a second for [ms], no bubble over one of [buttons].
        fun clear(ms: Int, buttons: List<Int>) = repeat(ms / 100) {
            compose.mainClock.advanceTimeBy(100)
            val over = bubbles().filter { bubble -> buttons.any { button(it).overlaps(bubble) } }
            assertTrue("bubbles $over over the buttons at ${it * 100} ms", over.isEmpty())
        }
        repeat(12) { react(it) }
        clear(1_000, listOf(R.string.camp_react))
        assertEquals(12, bubbles().size)
        react(12)
        assertEquals(12, bubbles().size)
        val low = bubbles().maxOf { it.bottom }
        val foot = compose.onNodeWithTag(CAMP).fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("the newest, just set off from the cover's foot: its bottom at $low, the cover's at $foot", low > foot - with(compose.density) { 32.dp.toPx() })
        compose.mainClock.advanceTimeBy(3_000)
        assertTrue(bubbles().isEmpty())
        // With animations removed: one shows a moment where it starts, without moving.
        reduced = true
        compose.mainClock.advanceTimeByFrame()
        react(13)
        val start = bubbles().single()
        compose.mainClock.advanceTimeBy(600)
        assertEquals(start.topLeft, bubbles().single().topLeft)
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue(bubbles().isEmpty())
        // React opens the picker (rx2, 4.4, the owner's layout B): this phone's six most sent (none yet: 4.3's six) and More,
        // one row of seven 48 dp high under the title row (4.5), 44 dp wide where there is room.
        fun bounds(words: Int) = compose.onNodeWithContentDescription(compose.activity.getString(words)).assertHasClickAction().getBoundsInRoot()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.camp_react)).performClick()
        compose.mainClock.advanceTimeByFrame()
        val first = (REACTION_WORDS.take(6) + R.string.camp_react_more).map(::bounds)
        first.forEachIndexed { n, button -> assertTrue("${n + 1}: ${button.right - button.left} by ${button.bottom - button.top}", button.right - button.left >= 40.dp && button.bottom - button.top >= 48.dp) }
        assertEquals(1, first.map { it.top }.distinct().size)
        assertTrue("left to right in order, More last", first.zipWithNext().all { (left, right) -> right.left >= left.right })
        REACTION_WORDS.drop(6).forEach { compose.onNodeWithContentDescription(compose.activity.getString(it)).assertDoesNotExist() }
        // More: the other twelve in two rows of six under the first, in the list's order and in its columns, each as wide as
        // the first row's (the owner's three rows of 6, 4.4, rx2); the first row keeps its emoji, order and places across;
        // More becomes Fewer in its place.
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.camp_react_more)).performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.camp_react_more)).assertDoesNotExist()
        val opened = (REACTION_WORDS.take(6) + R.string.camp_react_fewer).map(::bounds)
        assertEquals(first.map { it.left }, opened.map { it.left })
        assertEquals(1, opened.map { it.top }.distinct().size)
        val more = REACTION_WORDS.drop(6).map(::bounds).chunked(6)
        assertEquals(2, more.size)
        more.forEachIndexed { n, row ->
            assertEquals(opened.take(6).map { it.left }, row.map { it.left })
            assertEquals(opened.take(6).map { it.right - it.left }, row.map { it.right - it.left })
            assertEquals(1, row.map { it.top }.distinct().size)
            assertTrue("row ${n + 2} under the one before", row[0].top >= (if (n == 0) opened else more[n - 1])[0].bottom)
            row.forEach { button -> assertTrue("$button", button.bottom - button.top >= 48.dp) }
        }
        reduced = false
        compose.mainClock.advanceTimeByFrame()
        repeat(12) { react(14 + it) }
        clear(2_500, listOf(R.string.camp_react_close, R.string.camp_react_fewer) + REACTION_WORDS)
        // A tap on the cover with the picker open closes it and flips nothing (4.5, design 5.1); the next one flips.
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag(CAMP).performTouchInput { click(Offset(centerX, height / 4f)) }
        compose.waitForIdle()
        compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
        assertEquals(0, flips)
        compose.onNodeWithTag(CAMP).performTouchInput { click(Offset(centerX, height / 4f)) }
        compose.waitForIdle()
        assertEquals(1, flips)
    }

    @Test
    fun theEighteenReactionsAndFewerFitACoverOnTheNarrowestPhoneAtTwiceTheFontEachEmojiWholeAndNoneOverAnother() {
        // rx2 (4.4): a 320 dp phone's cover, the player's 24 dp each side, at the largest font Android offers; the picker
        // under the title row, 20 dp in from the phone's sides (4.5).
        compose.setContent { Shell(2f) { CoverAndPicker(272.dp) } }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.camp_react)).performClick()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.camp_react_more)).performClick()
        val picker = compose.onNodeWithTag(CAMP_PICKER_TAG).getBoundsInRoot()
        val emoji = (REACTION_WORDS + R.string.camp_react_fewer).map { words -> compose.onNodeWithContentDescription(compose.activity.getString(words)).assertHasClickAction().getBoundsInRoot() }
        emoji.forEachIndexed { n, button ->
            assertTrue("${n + 1} at $button, in the picker $picker on the phone", button.left >= picker.left && button.right <= picker.right && picker.left >= 0.dp && picker.right <= 320.dp)
            // Seven columns across 280 dp: 40 dp each, so every cell holds its whole 32 dp emoji, never made smaller; 48 dp high.
            assertTrue("${n + 1}: ${button.right - button.left} wide", button.right - button.left >= 32.dp && button.bottom - button.top >= 48.dp)
        }
        emoji.forEachIndexed { n, button ->
            emoji.drop(n + 1).forEach { other -> assertFalse("$button over $other", button.left < other.right && other.left < button.right && button.top < other.bottom && other.top < button.bottom) }
        }
        // Three rows of six, the first with Fewer, in the same columns.
        assertEquals(3, emoji.map { it.top }.distinct().size)
        val rows = REACTION_WORDS.indices.map { emoji[it] }.chunked(6)
        rows.drop(1).forEach { row -> assertEquals(rows[0].map { it.left }, row.map { it.left }) }
    }

    @Test
    fun thePickersFirstRowIsThisPhonesSixMostSentFixedWhileItIsOpenAndItOpensWithoutTheOthersEachTime() {
        val activity = compose.activity
        fun sent(counts: Map<String, Int>) = runBlocking { Lyrify.settings(activity).update { it.copy(camp = it.camp.copy(reactionsSent = counts)) } }
        fun words(emoji: String) = activity.getString(REACTION_WORDS[Messages.CAMP_REACTIONS.indexOf(emoji)])
        fun bounds(emoji: String) = compose.onNodeWithContentDescription(words(emoji)).getBoundsInRoot()
        fun inOneRow(emoji: List<String>) = emoji.map(::bounds).let { row ->
            assertEquals(emoji.toString(), 1, row.map { it.top }.distinct().size)
            assertTrue(emoji.toString(), row.zipWithNext().all { (left, right) -> right.left >= left.right })
        }
        try {
            sent(mapOf("🥁" to 5, "🐷" to 3, "🔥" to 3, "🎸" to 1))
            compose.setContent { Shell(1f) { CoverAndPicker(312.dp) } }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).performClick()
            // The most sent first, the fire before the pig face (both 3, the fire first in the list), the unsent after.
            inOneRow(listOf("🥁", "🔥", "🐷", "🎸", "❤️", "😂"))
            compose.onNodeWithContentDescription(words("🐖")).assertDoesNotExist()
            // Sent meanwhile, the pig now leads; the open row stays as it opened.
            sent(mapOf("🐖" to 9, "🥁" to 5))
            compose.waitForIdle()
            inOneRow(listOf("🥁", "🔥", "🐷", "🎸", "❤️", "😂"))
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_more)).performClick()
            inOneRow(listOf("😮", "👏", "🤘", "🐖", "😡", "💃"))
            inOneRow(listOf("😭", "😢", "🤯", "🫶", "😴", "😎"))
            // Closed and opened again: the new order, and the others hidden until More.
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_close)).performClick()
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).performClick()
            inOneRow(listOf("🐖", "🥁", "❤️", "🔥", "😂", "😮"))
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_more)).assertExists()
            compose.onNodeWithContentDescription(words("🐷")).assertDoesNotExist()
        } finally {
            sent(emptyMap())
        }
    }

    @Test
    fun aPickerOpenAgainAfterTheScreenIsRebuiltShowsThisPhonesSixMostSentNotANewPhones() {
        // Grok's review of rx2, round 2: a rotation, a font change or the process ending rebuilt the screen with the
        // picker open, its rows frozen from the defaults shown while the settings were read: 4.3's six.
        val activity = compose.activity
        fun sent(counts: Map<String, Int>) = runBlocking { Lyrify.settings(activity).update { it.copy(camp = it.camp.copy(reactionsSent = counts)) } }
        fun left(emoji: String) = compose.onNodeWithContentDescription(activity.getString(REACTION_WORDS[Messages.CAMP_REACTIONS.indexOf(emoji)])).getBoundsInRoot().left
        try {
            sent(mapOf("🎸" to 7, "🐷" to 2))
            val restoration = StateRestorationTester(compose)
            restoration.setContent { Shell(1f) { CoverAndPicker(312.dp) } }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).performClick()
            assertTrue(left("🎸") < left("🐷") && left("🐷") < left("❤️"))
            restoration.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_close)).assertExists()
            assertTrue("the guitar first, then the pig face, then the heart", left("🎸") < left("🐷") && left("🐷") < left("❤️"))
        } finally {
            sent(emptyMap())
        }
    }

    @Test
    fun onlyAReactionsArtPlaysTheAppsImageLoaderDecodesAnyOtherAnimatedImageStill() {
        // The lead on rx2: coil-gif's service loader put AnimatedImageDecoder on the app's one loader, so a GIF or WebP
        // cover preview in Covers and tags would have played. Only a reaction's own request asks for it.
        val activity = compose.activity
        val loader = songImageLoader(activity)
        assertTrue(loader.components.decoderFactories.none { it is AnimatedImageDecoder.Factory })
        // The same animated WebP: still as any other image, playing as a reaction.
        val still = runBlocking { loader.execute(ImageRequest.Builder(activity).data(R.raw.reaction_love).build()) }
        assertTrue("$still", (still as SuccessResult).image is BitmapImage)
        val playing = runBlocking { loader.execute(reactionArtRequest(activity, R.raw.reaction_love)) }
        assertTrue("$playing", ((playing as SuccessResult).image as? DrawableImage)?.drawable is Animatable)
    }

    @Test
    fun aStillReactionAtTwiceTheFontFitsTheNarrowestCellAsItsAnimationDoes() {
        // Grok's review of rx2: the plain emoji (animations removed, or its art not loading) was 26 sp, 52 dp at font 2,
        // clipped by its 48 dp cell, 42 dp on a 320 dp phone. It keeps the animation's size at every font, like an icon.
        compose.setContent {
            Shell(2f) {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    Box(Modifier.testTag(CAMP)) { ReactionEmoji(Messages.CAMP_REACTIONS[6]) }
                }
            }
        }
        val still = compose.onNodeWithTag(CAMP).getBoundsInRoot()
        assertTrue("${still.right - still.left} by ${still.bottom - still.top}", still.right - still.left <= 40.dp && still.bottom - still.top <= 40.dp)
    }

    @OptIn(ExperimentalCoilApi::class)
    @Test
    fun thePickersEmojiHoldStillOnTheirFirstFrameEachTapPlaysItOnceFromItsStartAndTheBubblesStillLoop() {
        // The owner on 4.4 (rp2): in the picker the emoji hold still and animate only when tapped. What each asks Coil
        // for, newest last: a still image is frame 0 of its WebP; once is one loop, then its end hands it back to the still.
        val activity = compose.activity
        val asked = mutableListOf<ImageRequest>()
        compose.setContent {
            Shell(1f) {
                CompositionLocalProvider(LocalInspectionMode provides true, LocalAsyncImagePreviewHandler provides AsyncImagePreviewHandler { _, request -> asked += request; AsyncImagePainter.State.Empty }) {
                    CoverAndPicker(312.dp)
                }
            }
        }
        fun words(emoji: String) = activity.getString(REACTION_WORDS[Messages.CAMP_REACTIONS.indexOf(emoji)])
        fun art(emoji: String) = asked.last { it.data == REACTION_ART[Messages.CAMP_REACTIONS.indexOf(emoji)] }
        fun still(emoji: String) = art(emoji).let { it.decoderFactory == null && it.useExistingImageAsPlaceholder }
        // Grok's review of rp2: once is never from memory (a still copy would show) and cuts from the still frame, which
        // shows until it is drawn, with no fade: the loader's crossfade would blend that frame into the play.
        fun once(emoji: String) = art(emoji).let {
            it.decoderFactory is AnimatedImageDecoder.Factory && it.repeatCount == 0 && it.memoryCachePolicy == CachePolicy.DISABLED &&
                it.useExistingImageAsPlaceholder && it.extras[Extras.Key.transitionFactory] == Transition.Factory.NONE
        }
        // Each AsyncImage asks Coil from its node, a frame after it is composed.
        fun tap(words: String) {
            compose.onNodeWithContentDescription(words).performClick()
            compose.mainClock.advanceTimeByFrame()
        }
        fun end(request: ImageRequest) {
            compose.runOnIdle { request.animationEndCallback!!() }
            compose.waitForIdle()
            compose.mainClock.advanceTimeByFrame()
        }
        val animated = Messages.CAMP_REACTIONS.filter { REACTION_ART[Messages.CAMP_REACTIONS.indexOf(it)] != R.drawable.reaction_pig_face }
        // A bubble plays its art over and over, as before.
        compose.waitForIdle()
        HuddleGraph.camp(activity).putReaction(CampReaction("cmVhY3Qtb25lLTEyMzQ1NA", "😂", 0))
        compose.waitForIdle()
        assertTrue("${art("😂")}", art("😂").decoderFactory is AnimatedImageDecoder.Factory && art("😂").repeatCount == AnimatedImageDrawable.REPEAT_INFINITE)
        // The first row, then all three: every one still.
        tap(activity.getString(R.string.camp_react))
        animated.take(6).forEach { assertTrue("$it plays in the first row", still(it)) }
        tap(activity.getString(R.string.camp_react_more))
        animated.forEach { assertTrue("$it plays in the three rows", still(it)) }
        // A tap plays that one once; the others stay still.
        tap(words("😂"))
        assertTrue("${art("😂")}", once("😂"))
        (animated - "😂").forEach { assertTrue("$it plays", still(it)) }
        // Tapped again while it plays: from its start.
        val first = art("😂")
        tap(words("😂"))
        val again = art("😂")
        assertTrue("$again", once("😂") && again !== first)
        // The first play's end, as its art goes, does not stop the second; the second's end rests it on frame 0.
        end(first)
        assertSame(again, art("😂"))
        end(again)
        assertTrue("${art("😂")}", still("😂"))
        // And a tap plays it once again.
        tap(words("😂"))
        assertTrue("${art("😂")}", once("😂"))
    }

    @Test
    fun thePickersPigFaceHoldsStillAndEachTapHopsItOnce() {
        // The owner on 4.4 (rp2): the pig face, Noto's still image that the app bounces, holds still in the picker too.
        val activity = compose.activity
        compose.mainClock.autoAdvance = false
        compose.setContent { Shell(1f) { CoverAndPicker(312.dp) } }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_more)).performClick()
        compose.mainClock.advanceTimeByFrame()
        val words = activity.getString(REACTION_WORDS[Messages.CAMP_REACTIONS.indexOf("🐷")])
        fun pig() = compose.onNodeWithContentDescription(words).captureToImage().asAndroidBitmap()
        val rest = pig()
        repeat(10) {
            compose.mainClock.advanceTimeBy(160)
            assertTrue("moved at ${(it + 1) * 160} ms", rest.sameAs(pig()))
        }
        // A tap: it hops (at 960 ms, its second hop, the tap's ripple long gone), then rests and stays so.
        compose.onNodeWithContentDescription(words).performClick()
        compose.mainClock.advanceTimeBy(960)
        assertFalse("still at 960 ms", rest.sameAs(pig()))
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue(rest.sameAs(pig()))
        // Grok's review of rp2: tapped again mid-hop, it hops from its start.
        compose.onNodeWithContentDescription(words).performClick()
        compose.mainClock.advanceTimeBy(320)
        val top = pig()
        assertFalse(rest.sameAs(top))
        compose.mainClock.advanceTimeBy(640)
        compose.onNodeWithContentDescription(words).performClick()
        compose.mainClock.advanceTimeBy(320)
        assertTrue("not from its start", top.sameAs(pig()))
        compose.mainClock.advanceTimeBy(1_600)
        assertTrue(rest.sameAs(pig()))
        repeat(10) {
            compose.mainClock.advanceTimeBy(160)
            assertTrue("moved again at ${(it + 1) * 160} ms", rest.sameAs(pig()))
        }
    }

    @Test
    fun aPickerLeftOpenWhenACampEndsIsClosedInTheNextOne() {
        // rp1: whether the picker is open is the player's now, which outlives a Camp; the next Camp opens with it closed,
        // as it did when the picker kept it.
        player()
        val activity = compose.activity
        camp(hosting)
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).performClick()
        compose.onNodeWithTag(CAMP_PICKER_TAG).assertExists()
        camp(CampView())
        camp(hosting)
        compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).assertExists()
    }

    @Test
    fun thePickerShowsThisPhonesSixMostSentFromTheFrameItOpens() {
        // Grok's review of rp1: composed only while open, the picker read the settings anew at each open, and its first
        // frames showed a new phone's six.
        val activity = compose.activity
        fun sent(counts: Map<String, Int>) = runBlocking { Lyrify.settings(activity).update { it.copy(camp = it.camp.copy(reactionsSent = counts)) } }
        try {
            sent(mapOf("🎸" to 7))
            compose.setContent { Shell(1f) { CoverAndPicker(312.dp) } }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithContentDescription(activity.getString(REACTION_WORDS[Messages.CAMP_REACTIONS.indexOf("🎸")])).assertExists()
        } finally {
            sent(emptyMap())
        }
    }

    @Test
    fun aPickerOpenWhenTheCampStopsTakingReactionsClosesAndNeverOpensAgainByItself() {
        // Grok's review of rp1, round 2: a member whose host left their friends, or went back to a KJB that sends no
        // reactions on, lost the react button with the picker still open, and it showed open again when the host came back.
        val activity = compose.activity
        val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleStorage
        val before = runBlocking { storage.state.first() }
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.LYRICS_LEVEL)
        fun friends(vararg friends: Friend) {
            runBlocking { assertTrue(storage.change { it.copy(friends = friends.toList()) }) }
            compose.waitForIdle()
        }
        try {
            friends(kit)
            player()
            camp(member)
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).performClick()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertExists()
            friends(kit.copy(level = Messages.LYRICS_LEVEL - 1))
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_close)).assertDoesNotExist()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
            friends(kit)
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_react)).assertExists()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
        } finally {
            runBlocking { storage.change { before } }
        }
    }

    @Test
    fun aTouchAnywhereOnThePickerIsThePickersNothingUnderItIsTapped() {
        // rp1 (4.4): the picker opens over the title and the artist, all three rows over the seek bar too. A finger between
        // its round emoji or on its rim is the picker's, never the title's, a link's or the seek bar's under it.
        var under = 0
        compose.setContent {
            Shell(1f) {
                var more by remember { mutableStateOf(false) }
                Box(Modifier.size(312.dp, 220.dp).testTag(CAMP)) {
                    Box(Modifier.fillMaxSize().clickable { under++ })
                    CampReactionPicker(hosting, social = false, open = true, more, { more = it }, {}, Modifier.padding(top = 16.dp))
                }
            }
        }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.camp_react_more)).performClick()
        compose.waitForIdle()
        val box = compose.onNodeWithTag(CAMP).getBoundsInRoot()
        val picker = compose.onNodeWithTag(CAMP_PICKER_TAG).getBoundsInRoot()
        val first = compose.onNodeWithContentDescription(compose.activity.getString(REACTION_WORDS[0])).getBoundsInRoot()
        val last = compose.onNodeWithContentDescription(compose.activity.getString(REACTION_WORDS.last())).getBoundsInRoot()
        // In the box's own place: the picker's rim at its top and its foot, and the corners between round emoji, first and last.
        val spots = listOf(
            DpOffset((picker.left + picker.right) / 2, picker.top + 1.dp),
            DpOffset((picker.left + picker.right) / 2, picker.bottom - 1.dp),
            DpOffset(first.right, first.top + 1.dp),
            DpOffset(last.left, last.bottom - 1.dp),
        )
        compose.onNodeWithTag(CAMP).performTouchInput {
            spots.forEach { spot -> click(Offset((spot.x - box.left).toPx(), (spot.y - box.top).toPx())) }
        }
        compose.waitForIdle()
        assertEquals("taps on the picker at $spots reached what is under it", 0, under)
        // Outside it, above its top, the tap is the one under it.
        compose.onNodeWithTag(CAMP).performTouchInput { click(Offset(centerX, ((picker.top - box.top) / 2).toPx())) }
        compose.waitForIdle()
        assertEquals(1, under)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun theReactButtonEndsTheTitleRowAndTheTitleStaysInTheMiddleAt320() = reactInTheTitleRow()

    @Test
    fun theReactButtonEndsTheTitleRowAndTheTitleStaysInTheMiddleAt360() = reactInTheTitleRow()

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun theReactButtonEndsTheTitleRowAndTheTitleStaysInTheMiddleAt411() = reactInTheTitleRow()

    @Test
    @Config(qualifiers = "w600dp-h960dp-xhdpi")
    fun theReactButtonEndsTheTitleRowAndTheTitleStaysInTheMiddleAt600() = reactInTheTitleRow()

    @Test
    fun theOpenPickerHangsFromTheTitleRowNeverOverTheCoverNorPastTheCampRowAt360() = pickerFromTheTitleRow()

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun theOpenPickerHangsFromTheTitleRowNeverOverTheCoverNorPastTheCampRowAt320() = pickerFromTheTitleRow()

    @Test
    @Config(qualifiers = "w800dp-h400dp-xhdpi")
    fun theOpenPickerHangsFromTheTitleRowNeverOverTheCoverNorPastTheCampRowInLandscape() = pickerFromTheTitleRow()

    @Test
    fun theOpenPickerHangsFromTheTitleRowNeverOverTheCoverNorPastTheCampRowWithGestureNavigation() = pickerFromTheTitleRow(navigation = 24.dp, gestures = 32.dp)

    @Test
    fun theOpenPickerHangsFromTheTitleRowNeverOverTheCoverNorPastTheCampRowWith3ButtonNavigation() = pickerFromTheTitleRow(navigation = 48.dp, gestures = 48.dp)

    @Test
    fun aTapAnywhereButThePickerClosesItAndReachesNothingUnderIt() {
        // Design 5.1: the open picker floats over Play's row; a finger meant to close it must never play.
        var plays = 0
        var open by mutableStateOf(true)
        compose.setContent {
            Shell(1f) {
                Box(Modifier.size(360.dp, 600.dp)) {
                    Box(Modifier.align(Alignment.BottomCenter).size(72.dp).testTag(CAMP).clickable { plays++ })
                    CampPickerLayer(hosting, social = false, open, { open = it }, top = 100, foot = 400)
                }
            }
        }
        compose.onNodeWithTag(CAMP_PICKER_TAG).assertExists()
        compose.onNodeWithContentDescription(compose.activity.getString(REACTION_WORDS[0])).performClick()
        compose.runOnIdle { assertTrue("an emoji keeps it open", open) }
        compose.onNodeWithTag(CAMP).performClick()
        compose.runOnIdle {
            assertEquals("Play under the open picker", 0, plays)
            assertFalse(open)
        }
        compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
        compose.onNodeWithTag(CAMP).performClick()
        compose.runOnIdle { assertEquals(1, plays) }
    }

    @Test
    fun theHeartRowAndThePhrasesShowOnlyInASocialCampTheHeartsUnderTheOtherTwelveInTheirColumns() {
        // 4.5 (design 3.1, 3.3 and 5.1, the owner's mockup): a host on 4.4 drops hearts and cues, so a Camp without its social
        // side keeps the eighteen alone.
        val activity = compose.activity
        var social by mutableStateOf(false)
        compose.setContent {
            Shell(1f) {
                var more by remember { mutableStateOf(true) }
                Box(Modifier.size(312.dp, 640.dp)) { CampReactionPicker(hosting, social, open = true, more, { more = it }, {}, Modifier) }
            }
        }
        fun bounds(words: String) = compose.onNodeWithContentDescription(words).assertHasClickAction().getBoundsInRoot()
        val hearts = HEART_WORDS.map(activity::getString)
        val phrases = listOf(
            R.string.camp_cue_riff, R.string.camp_cue_solo, R.string.camp_cue_up, R.string.camp_cue_wait, R.string.camp_cue_again, R.string.camp_cue_who,
            R.string.camp_cue_shit, R.string.camp_cue_fuck, R.string.camp_cue_fyeah, R.string.camp_cue_holy, R.string.camp_cue_damn,
        ).map(activity::getString)
        val celebrate = listOf("🍻", "🤘").map { activity.getString(R.string.camp_celebrate_with, it) }
        compose.waitForIdle()
        hearts.forEach { compose.onNodeWithContentDescription(it).assertDoesNotExist() }
        phrases.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithText(activity.getString(R.string.camp_celebrate)).assertDoesNotExist()
        social = true
        compose.waitForIdle()
        // The hearts: under the other twelve, in the first row's columns and widths, 48 dp high, each named for TalkBack.
        val first = REACTION_WORDS.take(6).map { bounds(activity.getString(it)) }
        val row = hearts.map(::bounds)
        assertEquals(first.map { it.left }, row.map { it.left })
        assertEquals(first.map { it.right - it.left }, row.map { it.right - it.left })
        assertEquals(1, row.map { it.top }.distinct().size)
        row.forEach { heart -> assertTrue("$heart", heart.bottom - heart.top >= 48.dp) }
        assertTrue("under the other twelve", row[0].top >= bounds(activity.getString(REACTION_WORDS.last())).bottom)
        // Under them the phrases, one row that scrolls across: the six lines and the swear lines (Clean words off), no Skip? for
        // the host, then Celebrate with its two. Each a button 48 dp high.
        (phrases + celebrate).forEach { words ->
            val chip = compose.onNode(hasText(words) or hasContentDescription(words)).performScrollTo().assertHasClickAction().getBoundsInRoot()
            assertTrue("$words at $chip", chip.top >= row[0].bottom && chip.bottom - chip.top >= 48.dp - 0.5.dp)
        }
        compose.onNodeWithText(activity.getString(R.string.camp_celebrate)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.camp_cue_skip)).assertDoesNotExist()
        compose.onNodeWithText(activity.getString(R.string.camp_cue_whoa)).assertDoesNotExist()
        // Fewer: the hearts go with the other twelve; the phrases stay.
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_fewer)).performClick()
        compose.waitForIdle()
        hearts.forEach { compose.onNodeWithContentDescription(it).assertDoesNotExist() }
        compose.onNodeWithText(phrases[0]).assertExists()
    }

    @Test
    fun aPhraseOrCelebrateTapClosesThePickerAndAnEmojiOrAHeartKeepsItOpen() {
        // 4.5 (design 3.3): one tap sends and closes. What it sends rides S1's Camp.cue, a stub here.
        val activity = compose.activity
        var open by mutableStateOf(true)
        compose.setContent {
            Shell(1f) {
                Box(Modifier.size(360.dp, 800.dp)) { CampPickerLayer(hosting, social = true, open, { open = it }, top = 100, foot = 2_000) }
            }
        }
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_more)).performClick()
        compose.onNodeWithContentDescription(activity.getString(HEART_WORDS[0])).performClick()
        compose.onNodeWithContentDescription(activity.getString(REACTION_WORDS[0])).performClick()
        compose.runOnIdle { assertTrue(open) }
        compose.onNodeWithText(activity.getString(R.string.camp_cue_riff)).performScrollTo().performClick()
        compose.runOnIdle { assertFalse(open) }
        compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
        open = true
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_celebrate_with, "🍻")).performScrollTo().performClick()
        compose.runOnIdle { assertFalse(open) }
    }

    @Test
    fun theHeartsAndPhrasesScrollInsideAPickerTooShortForThemEachWholeOnceScrolledToAtTwiceTheFont() {
        // 4.5 (design 5.1): the picker never runs past its foot; its rows scroll inside it, the phrases across too.
        val activity = compose.activity
        compose.setContent {
            Shell(2f) {
                Box(Modifier.size(360.dp, 600.dp)) { CampPickerLayer(hosting, social = true, open = true, {}, top = 100, foot = 700) }
            }
        }
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_more)).performClick()
        compose.waitForIdle()
        val picker = compose.onNodeWithTag(CAMP_PICKER_TAG).getBoundsInRoot()
        assertTrue("$picker", picker.bottom <= with(compose.density) { 700.toDp() } + 0.5.dp)
        val cells = HEART_WORDS.map(activity::getString) + listOf(R.string.camp_cue_riff, R.string.camp_cue_damn).map(activity::getString) + activity.getString(R.string.camp_celebrate_with, "🤘")
        cells.forEachIndexed { n, words ->
            // The phrases' row at the picker's foot first: a scroll to a phrase moves its row alone.
            if (n == HEART_WORDS.size) compose.onNodeWithTag(CAMP_PICKER_TAG).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
            val cell = compose.onNode(hasText(words) or hasContentDescription(words)).performScrollTo().getBoundsInRoot()
            assertTrue("$words at $cell, the picker at $picker", cell.left >= picker.left - 0.5.dp && cell.right <= picker.right + 0.5.dp && cell.top >= picker.top - 0.5.dp && cell.bottom <= picker.bottom + 0.5.dp)
            assertTrue("$words at $cell", cell.bottom - cell.top >= 48.dp - 0.5.dp)
        }
    }

    @Test
    fun withCleanWordsOnThePickerOffersTheCleanLinesInPlaceOfTheSwearLines() {
        // 4.5 (design 2.2 and 3.3): the sender's picker shows the loud or the clean set, as their own switch says.
        val activity = compose.activity
        fun clean(on: Boolean) = runBlocking { Lyrify.settings(activity).update { it.copy(camp = it.camp.copy(cleanWords = on)) } }
        val loud = listOf(R.string.camp_cue_shit, R.string.camp_cue_fuck, R.string.camp_cue_fyeah, R.string.camp_cue_holy, R.string.camp_cue_damn).map(activity::getString)
        val tame = listOf(R.string.camp_cue_whoa, R.string.camp_cue_hellyeah, R.string.camp_cue_noway).map(activity::getString)
        try {
            clean(true)
            compose.setContent {
                Shell(1f) {
                    Box(Modifier.size(360.dp, 640.dp)) { CampReactionPicker(hosting, social = true, open = true, more = false, {}, {}, Modifier) }
                }
            }
            compose.waitForIdle()
            tame.forEach { compose.onNodeWithText(it).assertExists() }
            loud.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
            compose.onNodeWithText(activity.getString(R.string.camp_cue_riff)).assertExists()
            clean(false)
            compose.waitForIdle()
            loud.forEach { compose.onNodeWithText(it).assertExists() }
            tame.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        } finally {
            clean(false)
        }
    }

    @Test
    fun aMembersSkipAsksOnceASongGreyedUntilAnotherPlaysAndTheHostHasNone() {
        // 4.5 (design 2.5): one ask per member per song; the chip greys until the song changes. The app's Camp sends it.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        var open by mutableStateOf(true)
        inTheAppsCamp(listOf(kit)) {
            val now = state.copy(campId = CAMP_ID, serverMs = System.currentTimeMillis())
            camp(member.copy(campId = CAMP_ID, state = now))
            compose.setContent {
                Shell(1f) {
                    Box(Modifier.size(360.dp, 640.dp)) { CampReactionPicker(rememberCampView(), social = true, open, more = false, {}, { open = false }, Modifier) }
                }
            }
            val skip = activity.getString(R.string.camp_cue_skip)
            compose.onNodeWithText(skip).performScrollTo().assertIsEnabled().performClick()
            compose.runOnIdle { assertFalse(open) }
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                sentTo(kit).any { it is Message.CampSignal && it.type == CampSignalType.ASK_SKIP }
            }
            open = true
            compose.onNodeWithText(skip).performScrollTo().assertIsNotEnabled()
            camp(member.copy(campId = CAMP_ID, state = now.copy(song = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 180_000), hash = "h-bell")))
            compose.onNodeWithText(skip).performScrollTo().assertIsEnabled()
            camp(hosting)
            compose.onNodeWithText(skip).assertDoesNotExist()
            compose.onNodeWithText(activity.getString(R.string.camp_cue_riff)).assertExists()
        }
    }

    @Test
    fun campSettingsHaveCleanWordsUnderJustYouForTheHostAndAMember() {
        // 4.5 (design 3.3): a personal switch, off by default.
        val activity = compose.activity
        var hosts by mutableStateOf(true)
        var cleaned: Boolean? = null
        compose.setContent {
            Shell(1f) {
                CampSettingsSheet(hosts, who = activity.getString(R.string.camp_control_you), rules = CampSettings(), lateMs = 0, keep = true, hostName = "Kit", cleanWords = false, onRules = {}, onKeep = {}, onLate = {}, onCleanWords = { cleaned = it }, onLeave = {}, onEnd = {}, onDismiss = {})
            }
        }
        for (host in listOf(true, false)) {
            hosts = host
            cleaned = null
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_clean_words))).fetchSemanticsNodes().size == 1 }
            compose.onNode(hasText(activity.getString(R.string.camp_just_you)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).performScrollTo()
            val switch = compose.onNode(hasText(activity.getString(R.string.camp_clean_words)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            switch.performScrollTo().assertIsOff().performClick()
            compose.runOnIdle { assertEquals(true, cleaned) }
        }
    }

    @Test
    fun eachCampQueueRowHasAHeartThatSavesASongHereAndSaysWhyNotForOneThatIsNot() {
        // 4.5 (design 3.6): Save from the Camp, a heart at each row's end; greyed for a song not here, a tap says why, as
        // the Camp row's heart does, and on a temporary copy asks to save it first.
        val activity = compose.activity
        val here = song("Music/Made up/Juniper Glass.mp3")
        val rows = listOf(
            CampQueueRow(lantern, null, now = true, local = null, you = true, wait = R.string.camp_save_ask),
            CampQueueRow(CardSong("Juniper Glass", "Kestrel", null, 187_000), "Bramwick", now = false, local = here),
            CampQueueRow(CardSong("Copper Sky", "Kestrel", null, 187_000), "Bramwick", now = false, local = null, wait = R.string.camp_wait_download),
            CampQueueRow(CardSong("Tide Bell", "Rook Ellery", null, 190_000), null, now = false, local = null),
        )
        var asked = 0
        compose.setContent {
            Shell(1.5f) {
                CampQueueSheet(rows, "", onAdd = null, onPlay = null, onOut = null, onMove = null, reorder = null, handle = { _, _, _ -> }, onDismiss = {}, onSaveAsk = { asked++ })
            }
        }
        fun heart(words: Int) = compose.onNode(hasContentDescription(activity.getString(words)) and hasClickAction())
        try {
            val title = compose.onNodeWithText("Juniper Glass").getBoundsInRoot()
            val shown = heart(R.string.lib_favourite_song).getBoundsInRoot()
            assertTrue("after the words, whole on the phone: $shown", shown.left >= title.right && shown.right <= 360.dp)
            heart(R.string.lib_favourite_song).performClick()
            compose.waitUntil(10_000) { runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == here.ref.path } }
            heart(R.string.lib_unfavourite).assertExists()
            for (words in listOf(R.string.camp_wait_download, R.string.player_not_on_phone)) {
                heart(words).performClick()
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(words))).fetchSemanticsNodes().isNotEmpty() }
            }
            compose.runOnIdle { assertEquals(0, asked) }
            heart(R.string.camp_save_ask).performClick()
            compose.runOnIdle { assertEquals(1, asked) }
        } finally {
            runBlocking { LibraryGraph.favourites(activity).setSongs(listOf(here.ref), false) }
        }
    }

    @Test
    fun aCampQueueRowNotHereSaysItComesOnceDownloadedWhileTheHostSendsSongsElseThatItIsNotOnThisPhone() {
        val activity = compose.activity
        val copper = CampSong(CardSong("Copper Sky", "Kestrel", null, 187_000), "h-copper", "s-kit")
        // Paused, so the songs stay where they are whatever the clock reads.
        fun queue(send: Boolean) = camp(member.copy(state = state.copy(playing = false, autoSend = send, next = listOf(copper))))
        fun hearts(words: Int) = compose.onAllNodes(hasContentDescription(activity.getString(words)) and hasClickAction()).fetchSemanticsNodes().size
        try {
            queue(send = true)
            compose.setContent { Shell(1f) { CampQueue(onClose = {}) } }
            compose.waitForIdle()
            assertTrue(hearts(R.string.camp_wait_download) >= 1)
            assertEquals(0, hearts(R.string.player_not_on_phone))
            queue(send = false)
            assertTrue(hearts(R.string.player_not_on_phone) >= 1)
        } finally {
            camp(CampView())
        }
    }

    @Test
    fun theCampRowIsIconsOnlyEachAsLargeAndAsHighAsThePlayersSecondRow() {
        // A song no other test makes a favourite: the app's favourites outlive a test.
        val ui = ui("/storage/emulated/0/Music/Made up/Juniper Glass.mp3")
        val connection = PlayerGraph.connection(compose.activity)
        compose.setContent {
            Shell(1f) {
                Column(Modifier.width(312.dp)) {
                    Box(Modifier.testTag(CAMP)) { CampRow(hosting, ui, onQueue = {}, onLibrary = {}, onMore = {}, onEnd = {}) }
                    Box(Modifier.testTag(NORMAL)) { SecondaryRow(ui, connection, onQueue = {}, onLibrary = {}) }
                }
            }
        }
        val activity = compose.activity
        // The owner's 4.2 r7: End, Queue, Add song and More had words under them, the heart none, so it sat higher.
        assertTrue(compose.onAllNodes(hasAnyAncestor(hasTestTag(CAMP)) and hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        val row = compose.onNodeWithTag(CAMP).getBoundsInRoot()
        val buttons = listOf(R.string.camp_end, R.string.player_queue, R.string.lib_favourite_song, R.string.camp_add_song, R.string.player_more).map { words ->
            compose.onNode(hasAnyAncestor(hasTestTag(CAMP)) and hasContentDescription(activity.getString(words))).getBoundsInRoot()
        }
        val normalRow = compose.onNodeWithTag(NORMAL).getBoundsInRoot()
        val heart = compose.onNode(hasAnyAncestor(hasTestTag(NORMAL)) and hasContentDescription(activity.getString(R.string.lib_favourite_song))).getBoundsInRoot()
        assertEquals("the rows' heights", (normalRow.bottom - normalRow.top).value, (row.bottom - row.top).value, 0.5f)
        for (button in buttons) {
            assertEquals("a button's top in its row", (heart.top - normalRow.top).value, (button.top - row.top).value, 0.5f)
            assertEquals("a button's width", (heart.right - heart.left).value, (button.right - button.left).value, 0.5f)
            assertEquals("a button's height", (heart.bottom - heart.top).value, (button.bottom - button.top).value, 0.5f)
        }
    }

    @Test
    fun theQueueHandleIsTheDashAloneOpensTheQueueByTapOrSwipeUpAndTellsTalkBackTheNextSong() {
        player()
        for (view in listOf(CampView(), hosting)) {
            camp(view)
            val activity = compose.activity
            // The owner's 4.2 r7: no "^ Next: <song>" under the dash, in a Camp or out of one.
            for (words in listOf("Next:", NEXT)) assertTrue(words, compose.onAllNodes(hasText(words, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            // TalkBack still hears which song comes next.
            val handle = compose.onNodeWithContentDescription(activity.getString(R.string.player_next_open, NEXT))
            val shown = handle.getBoundsInRoot()
            assertTrue("the handle is ${shown.bottom - shown.top} tall", shown.bottom - shown.top < 26.dp)
            // Thinner to see, still 48 dp to touch, across the player.
            val density = activity.resources.displayMetrics.density
            val touch = handle.fetchSemanticsNode().touchBoundsInRoot
            assertTrue("the handle is ${touch.height / density} dp tall to touch", touch.height >= 48 * density - 0.5f)
            val bar = compose.onNodeWithContentDescription(activity.getString(R.string.player_position)).getBoundsInRoot()
            assertEquals((bar.right - bar.left).value, touch.width / density, 1f)
            // A tap opens the queue; so does a swipe up from it.
            handle.performClick()
            compose.waitForIdle()
            queuePane().assertExists().performSemanticsAction(SemanticsActions.Dismiss)
            compose.waitForIdle()
            queuePane().assertDoesNotExist()
            handle.performTouchInput {
                down(center)
                repeat(10) { moveBy(Offset(0f, -40.dp.toPx())) }
                up()
            }
            compose.waitForIdle()
            queuePane().assertExists().performSemanticsAction(SemanticsActions.Dismiss)
            compose.waitForIdle()
            // Just under the dash, outside what is drawn but within the 48 dp to touch, a tap opens it too.
            compose.onRoot().performTouchInput { click(Offset(((shown.left + shown.right) / 2).toPx(), (shown.bottom + 4.dp).toPx())) }
            compose.waitForIdle()
            queuePane().assertExists().performSemanticsAction(SemanticsActions.Dismiss)
            compose.waitForIdle()
        }
    }

    @Test
    fun theGettingBarSaysWhichSongComesFromWhomWholeOnceAndShowsHowMuchCame() {
        // Owner, 2026-11-30: music plays on while the Camp's song comes, with clear words that KJB is getting it.
        camp(member.copy(state = state.copy(serverMs = System.currentTimeMillis(), autoSend = true), filling = true))
        val file = SongFile("h-lantern", "mp3", "file-9", "huddle.example", 62L * FileSeal.RECORD_BYTES, parts = 4, expiresAt = Long.MAX_VALUE, key = "key", token = "token")
        incoming(mapOf("file-9" to IncomingFile("file-9", null, lantern, file, FileStage.RECEIVING, got = 31)))
        compose.setContent { Shell(1.5f) { Box(Modifier.width(360.dp)) { CampBars() } } }
        compose.waitForIdle()
        val words = compose.activity.getString(R.string.camp_getting, lantern.title, "Kit")
        val text = compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        text.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        assertTrue("\"$words\" whole at 360 dp, font 1.5", (0 until results.single().lineCount).none { results.single().isLineEllipsized(it) })
        // TalkBack says it once, as it comes: a polite live region on words that stay as more of the song comes.
        assertEquals(LiveRegionMode.Polite, text.config[SemanticsProperties.LiveRegion])
        val bar = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo), useUnmergedTree = true)
        assertEquals(0.5f, bar.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0.01f)
        incoming(mapOf("file-9" to IncomingFile("file-9", null, lantern, file, FileStage.RECEIVING, got = 50)))
        compose.onNodeWithText(words, useUnmergedTree = true).assertExists()
        assertEquals(50f / 62, bar.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0.01f)
    }

    @Test
    fun inACampTheCoverTitleBarAndRowsAreWhereTheyAreOutOfOneAt360() = sameInACampAndOut()

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun inACampTheCoverTitleBarAndRowsAreWhereTheyAreOutOfOneAt412() = sameInACampAndOut()
}

/** The Camp queue, moments and bubbles, and what the app's Camp sends and says. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
internal class CampPlayerMomentsTest : CampPlayerFixtures() {
    /** Sense audit M-7: a live Camp plays at its own speed and never moves to or loops a part (PlaybackExtras.kt). */
    @Test
    fun inACampWrensOwnSpeedAndAbChipsAreLeftOut() {
        val extras = PlayerExtras.of(compose.activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            extras.ready.value
        }
        val ui = ui(own)
        var camp by mutableStateOf(false)
        try {
            compose.runOnUiThread { extras.change { it.copy(usual = Speed(1.25f), part = AbPart(own, 10_000, 20_000)) } }
            compose.setContent { Shell(1f) { ExtrasChips(ui, rememberPlayerExtras(), camp) } }
            val speed = compose.activity.getString(R.string.speed_value, speedNumber(1.25f))
            val part = compose.activity.getString(R.string.part_chip)
            compose.onNodeWithText(speed).assertExists()
            compose.onNodeWithText(part).assertExists()
            camp = true
            compose.waitForIdle()
            compose.onNodeWithText(speed).assertDoesNotExist()
            compose.onNodeWithText(part).assertDoesNotExist()
        } finally {
            compose.runOnUiThread { extras.change { it.copy(usual = Speed(), part = null) } }
        }
    }

    @Test
    fun theCampQueueSaysWhoAddedEachSongAfterItsArtistOnOneLineWithAHeartForTheirFavourites() {
        // v4.3 qi1, the owner on 4.2: "add info about the song from whom and is in favourite for this person".
        val long = CardSong("Harbour Bells", "The Made-up Saltmarsh Choir and Orchestra of Very Long Names", null, 233_000)
        val rows = listOf(
            CampQueueRow(lantern, null, now = true, local = null, you = true, favourite = true),
            CampQueueRow(long, "Juniper", now = false, local = null, favourite = true),
            CampQueueRow(CardSong("Copper Sky", "Kestrel", null, 187_000), "Bramwick", now = false, local = null),
            CampQueueRow(CardSong("Tide Bell", "Rook Ellery", null, 190_000), null, now = false, local = null),
        )
        compose.setContent {
            Shell(1.5f) {
                CampQueueSheet(rows, "", onAdd = null, onPlay = null, onOut = null, onMove = null, reorder = null, handle = { _, _, _ -> }, onDismiss = {})
            }
        }
        compose.onNodeWithText("· " + compose.activity.getString(R.string.camp_added_by_you), useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.camp_in_your_favourites), useUnmergedTree = true).assertExists()
        compose.onNodeWithText("· " + compose.activity.getString(R.string.camp_added_by, "Bramwick"), useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.camp_in_favourites, "Bramwick"), useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Rook Ellery", useUnmergedTree = true).assertExists()
        // A long artist is cut on its one line, never who added it, and the heart after them stays in sight (360 dp, font 1.5).
        fun layout(words: String) = mutableListOf<TextLayoutResult>().also { compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
        assertEquals(1, layout(long.artist!!).lineCount)
        assertTrue(layout(long.artist!!).isLineEllipsized(0))
        assertFalse(layout("· " + compose.activity.getString(R.string.camp_added_by, "Juniper")).isLineEllipsized(0))
        val heart = compose.onNodeWithContentDescription(compose.activity.getString(R.string.camp_in_favourites, "Juniper"), useUnmergedTree = true).getBoundsInRoot()
        assertTrue("the heart is ${heart.right - heart.left} wide, to ${heart.right}", heart.right - heart.left > 0.dp && heart.right <= 360.dp)
    }

    @Test
    fun aMemberWhoControlsTapsASongOfTheCampQueueToPlayItNowAsTheHostsRowsDoAndTheSongPlayingHasNoTap() {
        // pk1: a member's rows are the Camp's timeline, with no queue's rows under them.
        val rows = listOf(
            CampQueueRow(lantern, "Juniper", now = true, local = null),
            CampQueueRow(CardSong("Copper Sky", "Kestrel", null, 187_000), null, now = false, local = null, you = true),
            CampQueueRow(CardSong("Tide Bell", "Rook Ellery", null, 190_000), "Bramwick", now = false, local = null),
        )
        val played = mutableListOf<Int>()
        compose.setContent {
            Shell(1f) {
                CampQueueSheet(rows, "", onAdd = null, onPlay = { played += it }, onOut = null, onMove = null, reorder = null, handle = { _, _, _ -> }, onDismiss = {})
            }
        }
        compose.onNodeWithText("Tide Bell").performClick()
        compose.onNodeWithText(lantern.title).performClick()
        compose.onNodeWithText("Copper Sky").performClick()
        compose.runOnIdle { assertEquals(listOf(2, 1), played) }
    }

    @Test
    fun theLastSongOfACampQueueThatRanOutDrawsAsAnEndedRowWithNoGoldAndNoBars() {
        // u3-13: the host's Camp ran out, its only row the song that ended; it is no longer playing.
        var playing by mutableStateOf(true)
        compose.setContent {
            Shell(1f) {
                CampQueueSheet(listOf(CampQueueRow(lantern, null, now = playing, local = null)), "", end = compose.activity.getString(R.string.camp_ran_out_text), onAdd = null, onPlay = null, onOut = null, onMove = null, reorder = null, handle = { _, _, _ -> }, onDismiss = {})
            }
        }
        val ended = compose.onRoot().captureToImage().asAndroidBitmap()
        playing = false
        assertTrue("drawn as the song playing", ended.sameAs(compose.onRoot().captureToImage().asAndroidBitmap()))
    }

    @Test
    fun eachCampMomentSaysSection10sWordsFromItsSendersFaceForItsTimeAndTalkBackHearsJoinsLeavesDedicationsAndTheNewHost() {
        // 4.5 (design 2.6, 5.2 and 10): you are Wren; your own moments, and one named by no one, are You.
        val resources = compose.activity.resources
        val auk = CampFace("Auk", "f-auk", you = false, host = false, away = false)
        val wren = CampFace("Wren", "s-wren", you = true, host = true, away = false)
        fun note(moment: CampMoment, clean: Boolean = false, social: Boolean = true) = campNote(moment, "s-wren", clean, social, { self -> mapOf("s-auk" to auk, "s-wren" to wren)[self] }, resources)
        assertEquals(CampNote("Auk's in 🤘", auk, 3_400, announce = true, reply = "hello"), note(CampMoment.Joined("camp-1", "s-auk")))
        // Say hi only where its cue goes: a Camp whose host is on 4.4 has no social side.
        assertEquals(CampNote("Auk's in 🤘", auk, 3_400, announce = true), note(CampMoment.Joined("camp-1", "s-auk"), social = false))
        assertEquals(CampNote("Auk left: Rock on 🤘", auk, 3_400, announce = true), note(CampMoment.Left("camp-1", "s-auk", "rock")))
        assertEquals(CampNote("Auk left", auk, 3_400, announce = true), note(CampMoment.Left("camp-1", "s-auk", null)))
        // An unknown code reads as none.
        assertEquals("Auk left", note(CampMoment.Left("camp-1", "s-auk", "later"))?.words)
        assertEquals(CampNote("Auk: Grabbing a drink 🍺", auk, 3_400), note(CampMoment.Break("camp-1", "s-auk")))
        assertEquals(CampNote("You: Grabbing a drink 🍺", wren, 3_400), note(CampMoment.Break("camp-1", null)))
        assertEquals(CampNote("Auk: Back in the pit 🤘", auk, 3_400), note(CampMoment.Back("camp-1", "s-auk")))
        assertEquals(CampNote("Auk lost connection. KJB brings them back.", auk, 3_400), note(CampMoment.Lost("camp-1", "s-auk")))
        assertEquals(CampNote("Auk is back in sync", auk, 3_400), note(CampMoment.Found("camp-1", "s-auk")))
        assertEquals(CampNote("Auk starts a celebration", auk, 3_400), note(CampMoment.Celebrated("camp-1", "s-auk", "cheers")))
        assertEquals(CampNote("You start a celebration", wren, 3_400), note(CampMoment.Celebrated("camp-1", "s-wren", "rockout")))
        assertEquals(CampNote("Auk: ❤️ Thanks", auk, 3_400), note(CampMoment.Thanked("camp-1", "s-auk", "h-lantern")))
        // The new host, with the old host's goodbye after it; this phone's own new mic the Camp's toast says.
        assertEquals(CampNote("Passing the mic to Auk 🎤 Auk hosts now", auk, 3_400, announce = true), note(CampMoment.NewHost("camp-1", "s-auk", null)))
        assertEquals("Passing the mic to Auk 🎤 Auk hosts now · Peace out ✌️", note(CampMoment.NewHost("camp-1", "s-auk", "peace"))?.words)
        assertNull(note(CampMoment.NewHost("camp-1", "s-wren", "rock")))
        // A dedication shows 6.5 s, 9 s with ❤️ Thanks when it is to you.
        assertEquals(
            CampNote("Auk dedicates this to you: this solo is yours 🎸", auk, 9_000, announce = true, reply = "thanks", dedication = true),
            note(CampMoment.Dedicated("camp-1", "s-auk", "s-wren", "this solo is yours 🎸", "h-lantern")),
        )
        assertEquals(CampNote("For Auk, from You", wren, 6_500, announce = true, dedication = true), note(CampMoment.Dedicated("camp-1", "s-wren", "s-auk", null, "h-lantern")))
        // Phrases in the reader's words, never announced: a swear line loud, or its clean twin with Clean words on.
        assertEquals(CampNote("Fuuuuck 🔥", auk, 3_400, loud = true), note(CampMoment.Said("camp-1", "s-auk", "fuck")))
        assertEquals(CampNote("Hell yeah 🤘", auk, 3_400), note(CampMoment.Said("camp-1", "s-auk", "fuck"), clean = true))
        assertEquals(CampNote("Turn it up 🔊", wren, 3_400), note(CampMoment.Said("camp-1", "s-wren", "up")))
        assertEquals(CampNote("Let's rock 🤘", auk, 3_400), note(CampMoment.Said("camp-1", "s-auk", "hello")))
        // No bubble for the closing line (it rains, CampRain), a code no phone knows, or someone this phone never knew.
        assertNull(note(CampMoment.Closed("camp-1", "show")))
        assertNull(note(CampMoment.Said("camp-1", "s-auk", "boo")))
        assertNull(note(CampMoment.Joined("camp-1", "s-moss")))
        assertEquals("Say hi 🤘", resources.getString(R.string.camp_say_hi))
        assertEquals("❤️ Thanks", resources.getString(R.string.camp_thanks))
    }

    @Test
    fun whoMovedTheSongSaysItInTheCampsRockWordsFromTheirFaceWithThePlaceAsThePlayerShowsIt() {
        // Who moved: a Next, a Previous, a pick from the Camp queue or a seek, from the mover's face for a bubble's time.
        val auk = CampFace("Auk", "f-auk", you = false, host = false, away = false)
        val linnet = CampFace("Linnet", "f-linnet", you = false, host = false, away = false)
        fun note(moment: CampMoment) = campNote(moment, "s-wren", clean = false, social = true, { self -> mapOf("s-auk" to auk, "s-linnet" to linnet)[self] }, compose.activity.resources)
        // TalkBack hears each, as a join; the name gives way in a narrow bubble before the words, a pick's title may be cut.
        assertEquals(CampNote("Auk skipped the track ⏭", auk, 3_400, announce = true, name = "Auk"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.NEXT)))
        assertEquals(CampNote("Auk spun it back a track ⏮", auk, 3_400, announce = true, name = "Auk"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.PREVIOUS)))
        assertEquals(CampNote("Auk cued up Paper Lantern 🎸", auk, 3_400, announce = true, name = "Auk", title = "Paper Lantern"), note(CampMoment.Moved("camp-1", "s-auk", null, song = lantern)))
        // A skip the host (Auk here) let a member have: theirs, from their face; yours as "You"; the host's for one unknown.
        assertEquals(CampNote("Linnet called the skip ⏭", linnet, 3_400, announce = true, name = "Linnet"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.NEXT, asked = "s-linnet")))
        assertEquals("You called the skip ⏭", note(CampMoment.Moved("camp-1", "s-auk", CampAction.NEXT, asked = "s-wren"))?.words)
        assertEquals(CampNote("Auk skipped the track ⏭", auk, 3_400, announce = true, name = "Auk"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.NEXT, asked = "s-moss")))
        assertEquals(CampNote("Auk jumped to 1:23", auk, 3_400, announce = true, name = "Auk"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.SEEK, 83_000)))
        // A Previous that started the song again comes as a seek to its start (Camp's fold), as a drag to 0:00 does.
        assertEquals(CampNote("Auk ran it back from the top 🔁", auk, 3_400, announce = true, name = "Auk"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.SEEK, 0)))
        assertEquals("past an hour, as the player's clock", "Auk jumped to 1:02:03", note(CampMoment.Moved("camp-1", "s-auk", CampAction.SEEK, 3_723_000))?.words)
        assertNull("someone this phone never knew", note(CampMoment.Moved("camp-1", "s-moss", CampAction.NEXT)))
    }

    @Test
    fun whoMovedWithTheLongestNameAndTitleOffTheWireStaysInItsBubbleUnderTheBandAtMostTwoLinesWithNoMarkThatReordersIt() {
        // The name and a pick's title as a member's state brings them (Cards.kt cleans and caps both); the bubble's words
        // are two lines at most, cut with an ellipsis (CampBubble).
        val activity = compose.activity
        val raw = "\u202EAuk\u0007\u2066 " + "x".repeat(300)
        val wire = Messages.decode(
            Messages.encode(
                Message.CampState(
                    "m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", 3, 1_000, 0, true, lantern, "h-lantern",
                    members = listOf(CampMember(raw, CampMemberState.LISTENING, self = "AAECAwQFBgcICQoLDA0ODw")),
                    moved = CampMove("bW92ZS1vbmUtMTIzNDU2Nw", 1_000, "AAECAwQFBgcICQoLDA0ODw", null, song = lantern.copy(title = raw)),
                ),
            ),
        ) as Message.CampState
        val long = CampFace(wire.members.single().name, "s-long", you = false, host = false, away = false)
        val kit = CampFace("Kit", "s-kit", you = false, host = false, away = false)
        fun note(moment: CampMoment) = campNote(moment, "s-wren", clean = false, social = true, { self -> mapOf("s-long" to long, "s-kit" to kit)[self] }, activity.resources)!!
        var shown by mutableStateOf<IndexedValue<CampNote>?>(null)
        compose.setContent {
            Shell(1f) {
                Box(Modifier.width(360.dp).testTag(BAND)) {
                    CampBand(activity.getString(R.string.camp_yours), CampSync.Live(3), activity.getString(R.string.camp_control_you), "", faces(0) + listOf(long, kit), onClose = {}, onSettings = {}, onMembers = {}, note = shown)
                }
            }
        }
        fun bubble(note: CampNote): Rect {
            shown = IndexedValue((shown?.index ?: 0) + 1, note)
            compose.waitForIdle()
            return compose.onNodeWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).getBoundsInRoot().let { Rect(it.left.value, it.top.value, it.right.value, it.bottom.value) }
        }
        val one = bubble(note(CampMoment.Moved("camp-1", "s-kit", CampAction.NEXT)))
        val marks = "\u061C\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"
        for (moment in listOf(CampMoment.Moved("camp-1", "s-long", CampAction.NEXT), CampMoment.Moved("camp-1", "s-long", null, song = wire.moved!!.song))) {
            val words = note(moment).words
            assertTrue(words, words.startsWith("Auk x") && words.none { it.isISOControl() || it in marks })
            val box = bubble(note(moment))
            assertTrue("in the width: $box", box.left >= 0f && box.right <= 360f)
            // One line of labelLarge is 20 sp: a second at most, never a third.
            assertTrue("two lines at most: $box against one line's $one", box.height <= one.height + 20.5f)
        }
    }

    @Test
    fun whoMovedAtTwiceTheTextSizeCutsTheLongestNameNeverWhatTheyDidEitherDirection() {
        // A 40-character name at 2x text: the name ends in "…" so the words that say what they did always show whole, a
        // pick's up to its song; a short name stays as it is.
        val activity = compose.activity
        var direction by mutableStateOf(LayoutDirection.Ltr)
        var shown by mutableStateOf<IndexedValue<CampNote>?>(null)
        lateinit var measurer: TextMeasurer
        lateinit var style: TextStyle
        lateinit var density: Density
        val long = CampFace("W".repeat(Invites.NAME_MAX), "s-long", you = false, host = false, away = false)
        val arabic = CampFace("\u0639".repeat(Invites.NAME_MAX), "s-arabic", you = false, host = false, away = false)
        val kit = CampFace("Kit", "s-kit", you = false, host = false, away = false)
        fun note(moment: CampMoment) = campNote(moment, "s-wren", clean = false, social = true, { self -> listOf(long, arabic, kit).firstOrNull { it.key == self } }, activity.resources)!!
        compose.setContent {
            Shell(2f) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    measurer = rememberTextMeasurer()
                    style = MaterialTheme.typography.labelLarge
                    density = LocalDensity.current
                    Box(Modifier.width(360.dp).testTag(BAND)) {
                        CampBand(activity.getString(R.string.camp_yours), CampSync.Live(3), activity.getString(R.string.camp_control_you), "", faces(0) + listOf(long, arabic, kit), onClose = {}, onSettings = {}, onMembers = {}, note = shown)
                    }
                }
            }
        }
        fun bubble(note: CampNote): DpRect {
            shown = IndexedValue((shown?.index ?: 0) + 1, note)
            compose.waitForIdle()
            return compose.onNodeWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).getBoundsInRoot()
        }
        for (rtl in listOf(false, true)) {
            direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            // Two lines of every script and emoji a move's words can hold, each line as tall as theirs can be (an emoji's line
            // is taller than a plain one, 44 against 37 dp at 2x): no move's bubble is taller.
            val two = bubble(CampNote("W \u0639 ⏭ ⏮ 🔁 🎸\nW \u0639 ⏭ ⏮ 🔁 🎸", kit, 3_400))
            for (face in listOf(long, arabic)) {
                for (moment in listOf(
                    CampMoment.Moved("camp-1", face.key, CampAction.NEXT),
                    CampMoment.Moved("camp-1", face.key, CampAction.PREVIOUS),
                    CampMoment.Moved("camp-1", face.key, CampAction.SEEK, 3_723_000),
                    CampMoment.Moved("camp-1", face.key, CampAction.SEEK, 0),
                    CampMoment.Moved("camp-1", face.key, null, song = lantern.copy(title = "Paper Lantern (Live at the Harbour Hall, Extended Night Mix)")),
                )) {
                    val note = note(moment)
                    val did = note.words.removePrefix(face.name)
                    for (room in listOf(280.dp, 320.dp)) {
                        val px = with(density) { room.roundToPx() }
                        val words = campWords(note, measurer, style, px)
                        val whole = measurer.measure(words, style, constraints = Constraints(maxWidth = px))
                        // Cut only when the whole name leaves no room for what they did.
                        assertTrue("right to left $rtl, $room: $words", words.startsWith(face.name.take(1)) && words.endsWith(did) && (words == note.words || "…" in words))
                        assertTrue("right to left $rtl, $room: what they did in two lines, $words", whole.getLineForOffset((note.title?.let { words.lastIndexOf(it) } ?: words.length) - 1) <= 1)
                        if (note.title == null) assertTrue("right to left $rtl, $room: all of it in two lines, $words", whole.lineCount <= 2)
                    }
                    val box = bubble(note)
                    assertTrue("right to left $rtl: in the width, $box", box.left >= 0.dp && box.right <= 360.dp)
                    assertTrue("right to left $rtl: two lines at most, $box against two lines' $two", box.bottom - box.top <= two.bottom - two.top + 0.5.dp)
                }
            }
            assertTrue("40 W's give way at 280 dp", "…" in campWords(note(CampMoment.Moved("camp-1", long.key, CampAction.NEXT)), measurer, style, with(density) { 280.dp.roundToPx() }))
            assertEquals("a short name stays whole", "Kit skipped the track ⏭", campWords(note(CampMoment.Moved("camp-1", "s-kit", CampAction.NEXT)), measurer, style, with(density) { 280.dp.roundToPx() }))
        }
    }

    @Test
    fun aMoveNeverTakesADedicationsBubbleNorItsThanksAndADedicationTakesAMovesWhichTalkBackHears() {
        val activity = compose.activity
        inTheAppsCamp {
            camp(hosting)
            compose.mainClock.autoAdvance = false
            compose.setContent { Shell(1f) { CampHeader(rememberCampView(), onClose = {}, onSettings = {}, onMembers = {}) } }
            compose.mainClock.advanceTimeBy(500)
            val thanks = hasText(activity.getString(R.string.camp_thanks)) and hasClickAction()
            // A move's bubble speaks from its live region, as a join's does.
            val skipped = hasContentDescription(activity.getString(R.string.camp_moved_next, "Auk"))
            fun shows(matcher: SemanticsMatcher) = compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            fun say(moment: CampMoment, ms: Long) {
                said(moment)
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(ms)
            }
            // Dedication first: a move while it shows says nothing, and it keeps its 9 s and its Thanks.
            say(CampMoment.Dedicated("camp-1", "s-auk", "s-wren", null, "h-lantern"), 1_000)
            assertTrue(shows(thanks))
            say(CampMoment.Moved("camp-1", "s-auk", CampAction.NEXT), 500)
            assertFalse(shows(skipped))
            compose.mainClock.advanceTimeBy(7_000)
            assertTrue("8.5 s in, the dedication with its Thanks", shows(thanks))
            compose.mainClock.advanceTimeBy(1_500)
            assertFalse("gone at its time", shows(thanks))
            // Move first: it shows, and a dedication of the song it moved to takes its place for its whole time.
            say(CampMoment.Moved("camp-1", "s-auk", CampAction.NEXT), 1_000)
            assertTrue(shows(skipped))
            say(CampMoment.Dedicated("camp-1", "s-auk", "s-wren", null, "h-bell"), 1_000)
            assertFalse(shows(skipped))
            assertTrue(shows(thanks))
            compose.mainClock.advanceTimeBy(7_500)
            assertTrue("8.5 s in, the dedication with its Thanks", shows(thanks))
        }
    }

    @Test
    fun aBubbleHangsUnderTheBandWithItsTailOnTheSendersFaceAndYoursOrOneNotShownAtTheEndOfTheFaces() {
        // 4.5 (design 5.2, the owner's mockup C): the newest bubble in place of the one before.
        val activity = compose.activity
        var guests by mutableStateOf(2)
        var note by mutableStateOf<IndexedValue<CampNote>?>(null)
        compose.setContent {
            Shell(1f) {
                Box(Modifier.width(360.dp).testTag(BAND)) {
                    CampBand(activity.getString(R.string.camp_yours), CampSync.Live(guests + 1), activity.getString(R.string.camp_control_you), "", faces(guests), onClose = {}, onSettings = {}, onMembers = {}, note = note)
                }
            }
        }
        fun show(face: CampFace) {
            note = IndexedValue((note?.index ?: 0) + 1, CampNote("Solo time 🔥", face, 3_400))
            compose.waitForIdle()
        }
        fun tail() = compose.onAllNodesWithTag(CAMP_BUBBLE_TAIL_TAG, useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot.center.x
        fun dp(px: Float) = with(compose.density) { px.toDp() }
        val band = compose.onNodeWithTag(BAND).getBoundsInRoot()
        assertTrue("the band is ${band.bottom - band.top} tall", band.bottom - band.top <= 64.dp)
        val stack = compose.onNodeWithTag(CAMP_FACES_TAG).getBoundsInRoot()
        show(faces(2)[1])
        assertEquals((stack.left + 14.dp).value, dp(tail()).value, 1f)
        val bubble = compose.onNodeWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).getBoundsInRoot()
        assertTrue("under the band: $bubble, the band's foot at ${band.bottom}", bubble.top >= band.bottom - 0.5.dp)
        assertTrue("in the width: $bubble", bubble.left >= 0.dp && bubble.right <= 360.dp)
        show(faces(2)[2])
        assertEquals((stack.left + 14.dp + 20.dp).value, dp(tail()).value, 1f)
        show(faces(2)[0])
        assertEquals((stack.right - 14.dp).value, dp(tail()).value, 1f)
        // Six guests: four faces and "+2"; Skua's face is not shown.
        guests = 6
        compose.waitForIdle()
        show(faces(6)[6])
        assertEquals((compose.onNodeWithTag(CAMP_FACES_TAG).getBoundsInRoot().right - 14.dp).value, dp(tail()).value, 1f)
    }

    @Test
    fun aBubbleShowsForItsTimeTalkBackHearsOnlyTheMomentsItShouldAndItsButtonSendsItsCue() {
        // 4.5 (design 5.2 and 10): Say hi on a join sends hello, ❤️ Thanks on a dedication to you sends thanks.
        val activity = compose.activity
        val auk = CampFace("Auk", "f-auk", you = false, host = false, away = false)
        val replies = mutableListOf<String>()
        var gone = 0
        var note by mutableStateOf(IndexedValue(0, CampNote("Auk's in 🤘", auk, 3_400, announce = true, reply = "hello")))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell(1f) {
                Box(Modifier.width(360.dp)) {
                    key(note.index) { CampBubble(note.value, tail = 100f, onReply = { replies += it }, onGone = { gone++ }) }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        fun live() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion), useUnmergedTree = true).fetchSemanticsNodes().map { it.config[SemanticsProperties.ContentDescription].joinToString() }
        assertEquals(listOf("Auk's in 🤘"), live())
        compose.mainClock.advanceTimeBy(3_300)
        assertEquals(0, gone)
        compose.mainClock.advanceTimeBy(500)
        assertEquals(1, gone)
        // A phrase: decorative to TalkBack, as a reaction is.
        note = IndexedValue(1, CampNote("Solo time 🔥", auk, 3_400))
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(emptyList<String>(), live())
        compose.onNodeWithText("Solo time 🔥", useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(hasClickAction()).assertDoesNotExist()
        note = IndexedValue(2, CampNote("Auk's in 🤘", auk, 3_400, announce = true, reply = "hello"))
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.onNode(hasText(activity.getString(R.string.camp_say_hi)) and hasClickAction()).performClick()
        // A dedication to you stays 9 s.
        note = IndexedValue(3, CampNote("Auk dedicates this to you", auk, 9_000, announce = true, reply = "thanks", dedication = true))
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(listOf("Auk dedicates this to you"), live())
        compose.mainClock.advanceTimeBy(8_800)
        compose.onNode(hasText(activity.getString(R.string.camp_thanks)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf("hello", "thanks"), replies) }
        compose.mainClock.advanceTimeBy(600)
        assertEquals(2, gone)
    }

    @Test
    fun aCelebrationRains2_1SecondsThenFadesIn0_6AndWithReduceMotionItsDropsHoldStill() {
        // 4.5 (design 5.3, the owner's mockup): drops fall, bounce and fade on the Canvas alone; the closing line shows big
        // with its emoji raining, and TalkBack hears it.
        val activity = compose.activity
        var reduced by mutableStateOf(false)
        var line by mutableStateOf<String?>(null)
        var gone = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell(1f) {
                CompositionLocalProvider(LocalReducedMotion provides reduced) {
                    key(reduced, line) {
                        Box(Modifier.size(360.dp, 640.dp).testTag(CAMP)) { CampRain(line?.substringAfterLast(' ') ?: "🍻", line) { gone++ } }
                    }
                }
            }
        }
        fun frame() = compose.onNodeWithTag(CAMP).captureToImage().asAndroidBitmap()
        // At first every drop is still above the top.
        val clear = frame()
        compose.mainClock.advanceTimeBy(500)
        val falling = frame()
        assertFalse("no drops at 500 ms", clear.sameAs(falling))
        compose.mainClock.advanceTimeBy(300)
        assertFalse("still at 800 ms", falling.sameAs(frame()))
        compose.mainClock.advanceTimeBy(1_800)
        assertEquals(0, gone)
        compose.mainClock.advanceTimeBy(200)
        assertEquals(1, gone)
        reduced = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(300)
        val still = frame()
        assertFalse(clear.sameAs(still))
        compose.mainClock.advanceTimeBy(1_500)
        assertTrue("moved with Reduce motion", still.sameAs(frame()))
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(2, gone)
        line = activity.getString(R.string.camp_closing_show)
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.onNode(hasText(line!!) and SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)).assertExists()
        compose.mainClock.advanceTimeBy(2_800)
        assertEquals(3, gone)
    }

    @Test
    fun aLongTitleIsOneLineThatScrollsInACampAndOutTalkBackHearsItWholeAndTheCoverIsWhereAShortTitlesIs() {
        // The lead's fx10 choice b (4.5): one line in a Camp, beside the react button, so the cover keeps the place it has for
        // a short title, in a Camp and out of one (sameInACampAndOut). Since the marquee (2026-12-13) a long title is one
        // whole line out of a Camp too, scrolling; with Reduce motion two lines out of one and dots in one, as before
        // (withReduceMotionNothingScrollsAndBothLinesEndInDotsAsBefore).
        val core = PlayerGraph.core(compose.activity)
        val long = SongRef("/storage/emulated/0/Music/Made up/$LONG")
        player(listOf(long))
        val activity = compose.activity
        fun title(): Pair<TextLayoutResult, Float> {
            val node = compose.onNodeWithText(LONG, useUnmergedTree = true).fetchSemanticsNode()
            assertEquals("TalkBack hears the whole title", LONG, node.config[SemanticsProperties.Text].joinToString())
            return mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single() to node.boundsInRoot.height
        }
        fun cover(name: String) = compose.onNodeWithContentDescription(activity.getString(R.string.player_cover, name)).getBoundsInRoot()
        assertEquals("out of a Camp", 1, title().first.lineCount)
        assertFalse("out of a Camp, whole", title().first.isLineEllipsized(0))
        camp(hosting)
        val (layout, height) = title()
        assertEquals("in a Camp", 1, layout.lineCount)
        assertFalse("in a Camp, whole", layout.isLineEllipsized(0))
        assertEquals("one line high", layout.getLineBottom(0), height, 1f)
        val longCover = cover(LONG)
        compose.runOnUiThread { core.change { QueueBook().play(songs, 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book } }
        compose.waitForIdle()
        val shortCover = cover(TITLE)
        assertEquals("the cover's top", shortCover.top.value, longCover.top.value, 1f)
        assertEquals("the cover's width", (shortCover.right - shortCover.left).value, (longCover.right - longCover.left).value, 1f)
    }

    @Test
    fun theHostSeesTheAsksToSkipTheAppsCampShowsInTheBannerAndKeepOrSkipAnswersThem() {
        // 4.5 (design 2.5 and 5.3): the asks the Camp counted and shows (CampView.skipAsks), answered by Camp.answerSkip; no
        // sheet asks too.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val noted = NotedPlayer()
        val auk = CampAsk("f-auk", "Auk", 1)
        val kit = CampAsk("f-kit", "Kit", 1)
        val three = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Kit", CampMemberState.LISTENING, "s-kit"), CampMember("Moss", CampMemberState.STEPPED_OUT, "s-moss"))
        fun asked(vararg asks: CampAsk, members: List<CampMember> = three) = camp(hosting.copy(state = state.copy(members = members), asking = asks.first(), skipAsks = asks.toList()))
        val wants = activity.getString(R.string.camp_skip_wants, 2, 4)
        val keep = compose.onNode(hasText(activity.getString(R.string.camp_keep)) and hasClickAction())
        camp.attach(noted)
        try {
            compose.setContent {
                Shell(1f) {
                    CampBars()
                    CampAnswerSheets(rememberCampView())
                }
            }
            asked(auk)
            compose.onNodeWithText(activity.getString(R.string.camp_skip_wants, 1, 4)).assertExists()
            asked(auk, kit)
            compose.onNodeWithText(wants).assertExists()
            compose.onNodeWithText(activity.getString(R.string.camp_skip_asked, ListFormatter.getInstance().format(listOf("Auk", "Kit")))).assertExists()
            keep.performClick()
            compose.waitUntil(5_000) { camp.view.value.skipAsks.isEmpty() }
            compose.onNodeWithText(wants).assertDoesNotExist()
            asked(auk, kit)
            compose.onNode(hasText(activity.getString(R.string.camp_skip)) and hasClickAction()).performClick()
            compose.waitUntil(5_000) { noted.controls == listOf(CampAction.NEXT) }
            compose.onNodeWithText(wants).assertDoesNotExist()
            // One listening, the other away: one ask is all of them.
            asked(auk, members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Kit", CampMemberState.STEPPED_OUT, "s-kit")))
            compose.onNodeWithText(activity.getString(R.string.camp_skip_wants, 1, 3)).assertExists()
            keep.performClick()
            compose.waitUntil(5_000) { camp.view.value.skipAsks.isEmpty() }
            assertEquals(listOf(CampAction.NEXT), noted.controls)
        } finally {
            camp.attach(null)
        }
    }

    @Test
    fun theHostAddsAMembersSuggestionToTheAppsCampOrSaysNotNowFromItsBanner() {
        // 4.5 (design 2.4 and 5.3): Camp.answerSuggestion takes the first one off the list either way.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val bell = CampSuggestion("sg-1", "f-auk", "Auk", CampSong(CardSong("Brass Bell", "Kit Calloway", null, 180_000), "h-bell"))
        val suggests = activity.getString(R.string.camp_suggests, "Auk", "Brass Bell")
        compose.setContent { Shell(1f) { CampBars() } }
        camp(hosting.copy(suggestions = listOf(bell)))
        compose.onNodeWithText(suggests).assertExists()
        compose.onNode(hasText(activity.getString(R.string.camp_not_now)) and hasClickAction()).performClick()
        compose.waitUntil(5_000) { camp.view.value.suggestions.isEmpty() }
        compose.onNodeWithText(suggests).assertDoesNotExist()
        camp(hosting.copy(suggestions = listOf(bell)))
        compose.onNode(hasText(activity.getString(R.string.lib_add)) and hasClickAction()).performClick()
        compose.waitUntil(5_000) { toasts.current?.toast?.text == activity.getString(R.string.camp_suggest_added, "Brass Bell") }
        assertEquals(emptyList<CampSuggestion>(), camp.view.value.suggestions)
    }

    @Test
    fun aMemberHearsTheHostsAnswerToTheirSuggestionOnceFromTheAppsCamp() {
        // 4.5 (design 2.4): the host's states repeat the answer; it is said once, and not one standing as the app comes up.
        val activity = compose.activity
        camp(member.copy(suggestAnswer = CampSuggestAnswer("sg-0", added = true)))
        compose.setContent { Shell(1f) { CampHost() } }
        compose.waitForIdle()
        assertNull(toasts.current)
        camp(member.copy(suggestAnswer = CampSuggestAnswer("sg-1", added = true)))
        compose.waitUntil(5_000) { toasts.current?.toast?.text == activity.getString(R.string.camp_suggest_yes, "Kit") }
        toasts.current?.dismiss()
        camp(member.copy(state = state.copy(seq = 2), suggestAnswer = CampSuggestAnswer("sg-1", added = true)))
        compose.waitForIdle()
        assertNull("said once", toasts.current)
        camp(member.copy(suggestAnswer = CampSuggestAnswer("sg-2", added = false)))
        compose.waitUntil(5_000) { toasts.current?.toast?.text == activity.getString(R.string.camp_suggest_no, "Kit") }
    }

    @Test(timeout = 60_000)
    fun aPhraseFromThePickerShowsAsYourBubbleUnderTheBandAndAHeartFloatsAndCountsForTheFirstRow() {
        // 4.5 (design 3.3 and 5.2): the cue and the reaction go through the app's Camp, which hands them back at once.
        val activity = compose.activity
        val store = Lyrify.settings(activity)
        var open by mutableStateOf(true)
        inTheAppsCamp { moments ->
            var passed = false
            try {
                camp(hosting)
                compose.setContent {
                    Shell(1f) {
                        Column(Modifier.size(360.dp, 800.dp)) {
                            CampHeader(hosting, onClose = {}, onSettings = {}, onMembers = {})
                            Box(Modifier.size(360.dp, 600.dp)) {
                                CampReactions(hosting, Modifier.matchParentSize(), thump = null)
                                CampPickerLayer(hosting, social = true, open, { open = it }, top = 0, foot = 2_000)
                            }
                        }
                    }
                }
                compose.onNodeWithContentDescription(activity.getString(R.string.camp_react_more)).performClick()
                compose.waitForIdle()
                // Frame by frame, so the float and the bubble are seen before they fade.
                compose.mainClock.autoAdvance = false
                compose.onNodeWithContentDescription(activity.getString(HEART_WORDS[0])).performClick()
                compose.waitUntil(5_000) {
                    compose.mainClock.advanceTimeByFrame()
                    compose.onAllNodesWithTag(CAMP_REACTION_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
                // The tap's coroutine counts it once Camp.react is back, which can be after the float shows: with the clock
                // paused, only runCurrent runs it.
                compose.waitUntil(5_000) {
                    compose.mainClock.scheduler.runCurrent()
                    runBlocking { store.settings.first() }.camp.reactionsSent[Messages.CAMP_HEARTS[0]] == 1
                }
                compose.onNodeWithText(activity.getString(R.string.camp_cue_riff)).performScrollTo().performClick()
                compose.waitUntil(5_000) {
                    compose.mainClock.advanceTimeByFrame()
                    compose.onAllNodesWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
                assertEquals(listOf(CampMoment.Said("camp-1", "s-wren", "riff")), moments)
                passed = true
            } finally {
                // Bounded: a write stuck on the main looper fails the test instead of holding the shared Gradle lock, and a
                // timeout here never hides the body's own failure.
                val reset = runBlocking { withTimeoutOrNull(30.seconds) { store.update { it.copy(camp = it.camp.copy(reactionsSent = emptyMap())) } } }
                if (passed) assertTrue("the reset write timed out", reset != null)
            }
        }
    }

    @Test
    fun turnItUpThumpsTheCoverButNeverWithAnimationsRemoved() {
        // 4.5 (design 3.3, the owner's mockup): the moment the app's Camp says for the phrase.
        val activity = compose.activity
        var reduced by mutableStateOf(false)
        var open by mutableStateOf(true)
        val thump = androidx.compose.animation.core.Animatable(1f)
        inTheAppsCamp {
            camp(hosting)
            compose.setContent {
                Shell(1f) {
                    CompositionLocalProvider(LocalReducedMotion provides reduced) {
                        Box(Modifier.size(360.dp, 640.dp)) {
                            CampReactions(hosting, Modifier.matchParentSize(), thump)
                            CampPickerLayer(hosting, social = true, open, { open = it }, top = 0, foot = 2_000)
                        }
                    }
                }
            }
            val up = activity.getString(R.string.camp_cue_up)
            compose.onNodeWithText(up).performScrollTo().performClick()
            compose.waitUntil(5_000) { thump.value > 1.01f }
            compose.waitUntil(5_000) { thump.value == 1f }
            reduced = true
            open = true
            compose.onNodeWithText(up).performScrollTo().performClick()
            // A second, the IO thread's moment given its time to come.
            repeat(60) {
                Thread.sleep(5)
                compose.mainClock.advanceTimeByFrame()
                assertEquals("still with animations removed", 1f, thump.value, 0.001f)
            }
        }
    }

    @Test
    fun theEndSheetsLineEndsTheAppsCampAndRainsBigWithItsEmoji() {
        // 4.5 (design 3.7): Camp.end(closing) ends it here and hands the line back as its moment, which the rain shows.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        inTheAppsCamp { moments ->
            camp(hosting)
            compose.setContent {
                Shell(1f) {
                    Box(Modifier.size(360.dp, 800.dp)) {
                        CampSheetsHost(CampSheet.End) {}
                        CampRainHost()
                    }
                }
            }
            // Frame by frame, so the rain is seen before it ends.
            compose.mainClock.autoAdvance = false
            compose.onNode(hasText(activity.getString(R.string.camp_end_all)) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                camp.view.value.phase == CampPhase.ENDED
            }
            val line = activity.getString(R.string.camp_closing_show)
            // The rest of End runs on the activity's scope, handed back through the main looper.
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.mainClock.advanceTimeByFrame()
                compose.onAllNodes(hasText(line) and SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf(CampMoment.Closed("camp-1", "show")), moments)
            // Each line rains its own emoji.
            assertEquals(Messages.CAMP_CLOSERS.indices.map { activity.getString(CLOSING_WORDS[it]).substringAfterLast(' ') }, Messages.CAMP_CLOSERS.map(CLOSING_EMOJI::getValue))
        }
    }

    @Test
    fun theEndSheetsPassTheMicToOneTheAppsCampNeverHadKeepsTheCampAndSaysSo() {
        // fx17 with 4.5's End sheet: Camp.leave(handTo, bye) hands nothing to one not in it, and the Camp stays yours.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        inTheAppsCamp(listOf(friend)) { moments ->
            camp(hosting)
            compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.End) {} } }
            compose.onNode(hasText("Auk") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo().performClick()
            compose.onNode(hasText(activity.getString(R.string.camp_pass_to, "Auk")) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == activity.getString(R.string.camp_not_handed, "Auk")
            }
            assertEquals(CampPhase.HOSTING, camp.view.value.phase)
            assertEquals(emptyList<CampMoment>(), moments)
        }
    }

    @Test
    fun aMembersLeaveFromCampSettingsAndTheirLeaveSheetLeaveTheAppsCampWithTheirGoodbye() {
        // 4.5 (design 3.7): in a Camp with its social side, Leave the Camp opens the Leave sheet; its Leave goes with Cheers.
        // Kit's made-up keys cannot seal a LEAVE: Kit is no friend by then, so it goes nowhere.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        var sheet by mutableStateOf<CampSheet?>(CampSheet.Settings)
        inTheAppsCamp(listOf(kit)) { moments ->
            camp(member)
            compose.setContent { Shell(1f) { CampSheetsHost(sheet) { sheet = it } } }
            compose.onNode(hasText(activity.getString(R.string.camp_leave_camp)) and hasClickAction()).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(CampSheet.Leave, sheet) }
            val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleStorage
            runBlocking { assertTrue(storage.change { it.copy(friends = emptyList()) }) }
            compose.onNode(hasText(activity.getString(R.string.camp_bye_cheers)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo().performClick()
            compose.onNode(hasText(activity.getString(R.string.camp_leave)) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == activity.getString(R.string.camp_left)
            }
            assertEquals(CampPhase.LEFT, camp.view.value.phase)
            assertEquals(listOf(CampMoment.Left("camp-1", "s-wren", "cheers")), moments)
        }
    }

    @Test
    fun aMembersLeaveOnThePlayersCampRowOpensTheLeaveSheetInACampWithItsSocialSide() {
        // 4.5 (design 3.7): the goodbye first; with a host before 4.5 Leave goes at once, as aMembersHeartAndMore... checks.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        inTheAppsCamp(listOf(kit)) {
            player()
            camp(member)
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_leave)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(activity.getString(R.string.camp_say_goodbye)).assertExists()
            assertEquals(CampPhase.LISTENING, HuddleGraph.camp(activity).view.value.phase)
        }
    }

    @Test
    fun aMembersDrinkToggleInWhoIsInTheCampGoesThroughTheAppsCampAndTheirRowFollowsIt() {
        // 4.5 (design 3.7): Camp.drink, whose own moment shows here at once.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        inTheAppsCamp(listOf(kit)) { moments ->
            camp(member.copy(state = state.copy(members = state.members + CampMember("Wren", CampMemberState.LISTENING, "s-wren"))))
            compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.Members) {} } }
            compose.onNode(hasText(activity.getString(R.string.camp_drink)) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(activity.getString(R.string.camp_drink_back)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText("Wren") and hasText("${activity.getString(R.string.camp_you)} · ${activity.getString(R.string.camp_drink)}")).assertExists()
            assertEquals(listOf(CampMoment.Break("camp-1", "s-wren")), moments)
        }
    }

    @Test
    fun aOneSongAddFromThePickSheetGoesToTheAppsCampWithItsDedication() {
        // 4.5 (design 2.3): the host's Add to Auk reaches Camp.add, which names the song's dedication in the host's own queue.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val noted = NotedPlayer()
        // A play asks the session's controller: here the service binds to nothing (ReorderHandleTest).
        shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        val cards = listOf(ReadCard("c1", "f-kit", opened = false, songs = listOf(song("Music/Made up/$TITLE"))))
        inTheAppsCamp(listOf(friend)) {
            camp.attach(noted)
            camp(hosting)
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            compose.runOnIdle { playCards(activity, activity.lifecycleScope, toasts, activity.resources, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.remove_cancel))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText("Auk") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo().performClick()
            compose.onNode(hasText(activity.getString(R.string.camp_add)) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(10_000) { noted.next.isNotEmpty() }
            assertTrue(noted.next.single().path.endsWith(TITLE))
            assertEquals(setOf(CampDedication("s-auk")), camp.view.value.addedBy.values.mapTo(HashSet()) { it.dedication })
        }
    }

    @Test
    fun aMembersCampRowSuggestsASongOnlyInACampWithItsSocialSide() {
        // 4.5 (design 2.4): a member the host lets add nothing.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        inTheAppsCamp(listOf(kit)) {
            compose.setContent { Shell(1f) { CampRow(member, ui(own), onQueue = {}, onLibrary = {}, onMore = {}, onEnd = {}) } }
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_suggest_song)).assertExists()
        }
        inTheAppsCamp(listOf(kit.copy(level = Messages.CAMP_LEVEL))) {
            compose.waitForIdle()
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_suggest_song)).assertDoesNotExist()
            compose.onNodeWithContentDescription(activity.getString(DockTab.LIBRARY.label)).assertExists()
        }
    }

    @Test
    fun aMembersSuggestionFromThePickSheetGoesToTheHostOfTheAppsCampAndASecondWaitsForItsAnswer() {
        // 4.5 (design 2.4): Camp.suggest sends an ADD that asks; one at a time until the host answers.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        // A play asks the session's controller: here the service binds to nothing (ReorderHandleTest).
        shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        // No space in its name, so the hash NotedPlayer makes of it is one a message carries.
        val cards = listOf(ReadCard("c1", "f-kit", opened = false, songs = listOf(song("Music/Made up/Brass-Bell.mp3"))))
        inTheAppsCamp(listOf(kit)) {
            camp.attach(NotedPlayer())
            // Its songs' keep answered, so the pick sheet is what shows.
            camp(member.copy(campId = CAMP_ID, state = state.copy(campId = CAMP_ID), keep = false))
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            for (words in listOf(activity.getString(R.string.camp_suggest_sent, "Kit"), activity.getString(R.string.camp_suggest_wait))) {
                compose.runOnIdle { playCards(activity, activity.lifecycleScope, toasts, activity.resources, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.remove_cancel))).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(hasText(activity.getString(R.string.camp_suggest)) and hasClickAction()).performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    toasts.current?.toast?.text == words
                }
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.remove_cancel))).fetchSemanticsNodes().isEmpty() }
            }
            val suggested = sentTo(kit).filterIsInstance<Message.CampSignal>().filter { it.type == CampSignalType.ADD }
            assertEquals(listOf(true to "Brass-Bell.mp3"), suggested.map { it.suggest to it.song?.title })
        }
    }

    @Test
    fun aMembersSuggestionThatDoesNotGetThroughSaysSo() {
        // 4.5 (design 2.4): Camp.suggest's NOT_SENT has its own line; WAIT keeps "One song at a time".
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        val cards = listOf(ReadCard("c1", "f-kit", opened = false, songs = listOf(song("Music/Made up/Brass-Bell.mp3"))))
        // The server never answers: the ADD does not get through.
        inTheAppsCamp(listOf(kit), answer = PostAnswer.NO_ANSWER) {
            camp.attach(NotedPlayer())
            camp(member.copy(campId = CAMP_ID, state = state.copy(campId = CAMP_ID), keep = false))
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            compose.runOnIdle { playCards(activity, activity.lifecycleScope, toasts, activity.resources, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.remove_cancel))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(activity.getString(R.string.camp_suggest)) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == "Your suggestion didn't get through. Hit it again 🤘"
            }
        }
    }

    @Test
    fun aMembersSkipOnTheAppsCampAsksTheHostOnceWithItsCueAndStaysGreyedWhileUnanswered() {
        // 4.5 (design 2.5): Camp.askSkip sends ASK_SKIP and the cue Skip?; one a song, so the picker sends no second one.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        var open by mutableStateOf(true)
        inTheAppsCamp(listOf(kit)) { moments ->
            camp(member.copy(campId = CAMP_ID, state = state.copy(campId = CAMP_ID)))
            compose.setContent {
                Shell(1f) {
                    Box(Modifier.size(360.dp, 640.dp)) { CampReactionPicker(rememberCampView(), social = true, open, more = false, {}, { open = false }, Modifier) }
                }
            }
            val skip = activity.getString(R.string.camp_cue_skip)
            compose.onNodeWithText(skip).performScrollTo().performClick()
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                sentTo(kit).any { it is Message.CampReact && it.cues.any { cue -> cue.code == "skip" } }
            }
            fun asks() = sentTo(kit).count { it is Message.CampSignal && it.type == CampSignalType.ASK_SKIP }
            assertEquals(1, asks())
            assertEquals(listOf(CampMoment.Said(CAMP_ID, "s-wren", "skip")), moments)
            open = true
            compose.onNodeWithText(skip).performScrollTo().assertIsNotEnabled()
            // The host has not answered, the song plays on: no second ask.
            runBlocking { assertFalse(camp.askSkip()) }
            assertEquals(1, asks())
        }
    }

    @Test
    fun theCampQueueAndThePlayerSayWhoTheSongsAreForAsTheAppsCampTellsThem() {
        // 4.5 (design 3.2): the playing song's dedication and each next one's, from the host's state.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        val bell = CampSong(CardSong("Brass Bell", "Kit Calloway", null, 180_000), "h-bell", "s-wren", dedication = CampDedication("s-auk"))
        // Paused, so the songs stay where they are whatever the clock reads.
        val dedicated = member.copy(state = state.copy(playing = false, by = "s-kit", dedication = CampDedication("s-wren"), next = listOf(bell), members = state.members + CampMember("Wren", CampMemberState.LISTENING, "s-wren")))
        inTheAppsCamp(listOf(kit)) {
            camp(dedicated)
            compose.setContent { Shell(1f) { CampQueue(onClose = {}) } }
            compose.waitForIdle()
            val you = activity.getString(R.string.camp_you_in_list)
            compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by, "Kit") + " · " + activity.getString(R.string.camp_queue_for, you), useUnmergedTree = true).assertExists()
            compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by_you) + " · " + activity.getString(R.string.camp_queue_for, "Auk"), useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun aTimelineHostsCampQueueSaysWhoEachSongIsForAsTheAppsCampsTimelineHasIt() {
        // 4.5 (design 3.2): the host's rows are its Timeline's entries, each with its dedication.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val bell = CardSong("Brass Bell", "Kit Calloway", null, 180_000)
        val tide = CardSong("Tide Bell", "Rook Ellery", null, 190_000)
        inTheAppsCamp(listOf(friend)) {
            val serverNow = camp.serverNow()!!
            val line = Timeline.started("s-wren", listOf(Timeline.Entry(1, lantern, "h-lantern"), Timeline.Entry(2, bell, "h-bell", by = "s-wren", dedication = CampDedication("s-auk")), Timeline.Entry(3, tide, "h-tide", by = "s-auk", dedication = CampDedication("s-wren"))), 0, 0, serverNow)
            camp(CampView(CampPhase.HOSTING, "camp-1", null, "Wren", line.at(serverNow, state).wire(null)))
            runBlocking { camp.putLine(line, emptyMap()) }
            compose.setContent { Shell(1f) { CampQueue(onClose = {}) } }
            compose.waitForIdle()
            val you = activity.getString(R.string.camp_you_in_list)
            compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by_you) + " · " + activity.getString(R.string.camp_queue_for, "Auk"), useUnmergedTree = true).assertExists()
            compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by, "Auk") + " · " + activity.getString(R.string.camp_queue_for, you), useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun thePlayerSaysWhoTheSongPlayingIsForAsTheAppsCampTellsIt() {
        // 4.5 (design 3.2): under the artist, in a Camp only.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        val forYou = activity.getString(R.string.camp_dedicates_you, "Kit")
        inTheAppsCamp(listOf(kit)) {
            player()
            camp(member.copy(state = state.copy(playing = false, by = "s-kit", dedication = CampDedication("s-wren"), members = state.members + CampMember("Wren", CampMemberState.LISTENING, "s-wren"))))
            compose.onNodeWithText(forYou).assertExists()
            camp(CampView())
            compose.onNodeWithText(forYou).assertDoesNotExist()
        }
    }
}

/** A Camp's end and recap, dedications, and asks to skip. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
internal class CampPlayerRecapTest : CampPlayerFixtures() {
    @Test
    fun theCampEndedCardSaysTheSongPlaysOnAndTheRecapIsReadyAndSeeTheRecapOpensIt() {
        // 4.5 (design 3.8 and 10, the owner's mockup).
        val activity = compose.activity
        var left by mutableStateOf(false)
        var micTo by mutableStateOf<String?>(null)
        var opened = 0
        var insights = 0
        compose.setContent { Shell(fontScale) { Box(Modifier.width(360.dp)) { CampEndedCard(left, micTo, Modifier, onInsights = { insights++ }) { opened++ } } } }
        compose.onNodeWithText("CAMP ENDED").assertExists()
        compose.onNodeWithText(activity.getString(R.string.camp_plays_on)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.camp_recap_ready)).assertExists()
        compose.onNode(hasText(activity.getString(R.string.camp_see_recap)) and hasClickAction()).performClick()
        compose.onNode(hasText(activity.getString(R.string.recap_see_insights)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(1 to 1, opened to insights) }
        // Side by side, or the second under the first where they do not fit (the mockup's wrap): each whole on one line.
        for (scale in listOf(1f, 1.5f)) {
            fontScale = scale
            compose.waitForIdle()
            for (words in listOf(activity.getString(R.string.camp_see_recap), activity.getString(R.string.recap_see_insights))) {
                val node = compose.onNodeWithText(words, useUnmergedTree = true)
                val layout = mutableListOf<TextLayoutResult>().also { node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
                assertEquals("$words at $scale", 1, layout.lineCount)
                assertFalse("$words at $scale", layout.isLineEllipsized(0))
                assertTrue("$words at $scale", node.getBoundsInRoot().right <= 360.dp)
            }
        }
        left = true
        compose.onNodeWithText("YOU LEFT THE CAMP").assertExists()
        compose.onNodeWithText("CAMP ENDED").assertDoesNotExist()
        // Left by passing the mic: who has it now, in place of the song playing on (the owner's mockup).
        micTo = "Auk"
        compose.onNodeWithText("Auk has the mic 🎤").assertExists()
        compose.onNodeWithText(activity.getString(R.string.camp_plays_on)).assertDoesNotExist()
        // Section 10's words.
        assertEquals("The song plays on, just for you", activity.getString(R.string.camp_plays_on))
        assertEquals("Your recap is ready. Everything else from the Camp is deleted.", activity.getString(R.string.camp_recap_ready))
        assertEquals("See the recap", activity.getString(R.string.camp_see_recap))
    }

    @Test
    fun theHuddlePagesCampCardShowsTheCampEndedCardOverStartACampWhileTheLastCampsRecapIsHere() {
        // 4.5 (design 3.8): CampLog.recapOf of the Camp this phone was in last, ended or left.
        val activity = compose.activity
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-ended", now - 600_000, hosted = false, endedAt = now, lastSeen = now)) })
        fun shows(words: String) = compose.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty()
        var start by mutableStateOf(true)
        camp(CampView(CampPhase.ENDED, "camp-ended", "f-kit", "Kit"))
        compose.setContent { Shell(1f) { CampCardHost(Modifier, start = start) } }
        compose.waitUntil(10_000) { shows("CAMP ENDED") }
        compose.onNodeWithText(activity.getString(R.string.camp_card_text)).assertExists()
        camp(CampView(CampPhase.LEFT, "camp-ended", "f-kit", "Kit"))
        compose.waitUntil(10_000) { shows("YOU LEFT THE CAMP") }
        assertFalse(shows("Auk has the mic 🎤"))
        // The mic passed as this phone left: the card for that Camp says who has it.
        camp(CampView(CampPhase.LEFT, "camp-ended", "f-kit", "Kit", micTo = "Auk"))
        compose.waitUntil(10_000) { shows("Auk has the mic 🎤") }
        assertFalse(shows(activity.getString(R.string.camp_plays_on)))
        // A Camp with no recap here shows none, nor does Library's card.
        camp(CampView(CampPhase.ENDED, "camp-unknown", "f-kit", "Kit"))
        compose.waitUntil(10_000) { !shows("CAMP ENDED") }
        compose.onNodeWithText(activity.getString(R.string.camp_card_text)).assertExists()
        camp(CampView(CampPhase.ENDED, "camp-ended", "f-kit", "Kit"))
        compose.waitUntil(10_000) { shows("CAMP ENDED") }
        start = false
        compose.waitForIdle()
        assertFalse(shows("CAMP ENDED"))
    }

    @Test
    fun seeTheRecapOnTheCampEndedCardOpensTheCampsRecap() {
        // 4.5 (design 3.8): FullScreen.CampRecap, drawn by the shell.
        val activity = compose.activity
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-seen", now - 600_000, hosted = false, endedAt = now, lastSeen = now)) })
        val nav = Navigator(NavState.start(DockTab.TOOLS).open(Page.Huddle()))
        camp(CampView(CampPhase.ENDED, "camp-seen", "f-kit", "Kit"))
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampCardHost(Modifier, start = true) } } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("CAMP ENDED").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(activity.getString(R.string.camp_see_recap)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf<FullScreen>(FullScreen.CampRecap("camp-seen")), nav.state.views) }
    }

    @Test
    fun seeInInsightsOnTheCampEndedCardOpensInsightsCampRecaps() {
        // 4.5 (design 3.8, the owner's mockup): beside See the recap, as the recap's own button does.
        val activity = compose.activity
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-seen", now - 600_000, hosted = false, endedAt = now, lastSeen = now)) })
        val nav = Navigator(NavState.start(DockTab.TOOLS).open(Page.Huddle()))
        camp(CampView(CampPhase.ENDED, "camp-seen", "f-kit", "Kit"))
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampCardHost(Modifier, start = true) } } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("CAMP ENDED").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(activity.getString(R.string.recap_see_insights)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(Page.CampRecaps, nav.state.pages.last()) }
    }

    @Test
    fun aMembersCampEndedOutOfThePlayerSaysSoWithSeeTheRecapAndInThePlayerAsBefore() {
        // 4.5 (design 3.8): "The Camp ended." with See the recap while its recap is here; in the player, who ended it.
        val activity = compose.activity
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-1", now - 600_000, hosted = false, endedAt = null, lastSeen = now)) })
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        camp(member)
        camp(member.copy(phase = CampPhase.ENDED))
        compose.waitUntil(10_000) { toasts.current?.toast == Toast(activity.getString(R.string.camp_ended_recap), R.drawable.ic_local_fire_department, action = activity.getString(R.string.camp_see_recap)) }
        toasts.current?.dismiss(acted = true)
        compose.waitUntil(10_000) { nav.state.views == listOf(FullScreen.CampRecap("camp-1")) }
        compose.runOnUiThread { nav.close(FullScreen.CampRecap("camp-1")) }
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        camp(member)
        camp(member.copy(phase = CampPhase.ENDED))
        compose.waitUntil(10_000) { toasts.current?.toast?.text == activity.getString(R.string.camp_ended_by, "Kit") }
        // In the player its recap opens over it, once the closing line has had its time.
        compose.waitUntil(10_000) { nav.state.views == listOf(FullScreen.Player, FullScreen.CampRecap("camp-1")) }
    }

    @Test
    fun aCampEndedOrLeftInThePlayerOpensItsRecapOverIt() {
        // 4.5 (design 3.8): every phone gets its own recap as the Camp ends for it, the host's and one who left too.
        val activity = compose.activity
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-1", now - 600_000, hosted = true, endedAt = null, lastSeen = now)) })
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        camp(hosting)
        camp(hosting.copy(phase = CampPhase.ENDED))
        compose.waitUntil(10_000) { nav.state.views == listOf(FullScreen.Player, FullScreen.CampRecap("camp-1")) }
        compose.runOnUiThread { nav.close(FullScreen.CampRecap("camp-1")) }
        camp(member)
        camp(member.copy(phase = CampPhase.LEFT))
        compose.waitUntil(10_000) { nav.state.views == listOf(FullScreen.Player, FullScreen.CampRecap("camp-1")) }
        // Out of the player, a host's End and a Leave say so themselves (their sheets' toasts): no recap opens.
        compose.runOnUiThread { nav.close(FullScreen.CampRecap("camp-1")) }
        compose.runOnUiThread { nav.close(FullScreen.Player) }
        camp(hosting)
        camp(hosting.copy(phase = CampPhase.ENDED))
        compose.waitForIdle()
        Thread.sleep(3_500)
        compose.runOnIdle { assertEquals(emptyList<FullScreen>(), nav.state.views) }
    }

    @Test
    fun aJoinInACampWithoutItsSocialSideShowsItsBubbleWithNoSayHi() {
        // 4.5 (design 2.1): Kit is on 4.4, so Wren's hello would go nowhere; the join still shows.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.CAMP_LEVEL)
        inTheAppsCamp(listOf(kit)) {
            camp(member)
            compose.setContent { Shell(1f) { CampHeader(rememberCampView(), onClose = {}, onSettings = {}, onMembers = {}) } }
            said(CampMoment.Joined("camp-1", "s-auk"))
            compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Auk's in 🤘"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(activity.getString(R.string.camp_say_hi)), useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun thanksOnADedicationToYouSendsItsCueAndFloatsAHeart() {
        // 4.5 (design 2.3, the owner's mockup's thank()): the cue thanks, and a ❤️ as a reaction, through the app's Camp.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val floated = CopyOnWriteArrayList<String>()
        inTheAppsCamp { moments ->
            val heard = CoroutineScope(Dispatchers.Unconfined).launch { camp.reactions.collect { floated += it.emoji } }
            try {
                camp(hosting)
                compose.setContent { Shell(1f) { CampHeader(rememberCampView(), onClose = {}, onSettings = {}, onMembers = {}) } }
                said(CampMoment.Dedicated("camp-1", "s-auk", "s-wren", null, "h-lantern"))
                val thanks = hasText(activity.getString(R.string.camp_thanks)) and hasClickAction()
                compose.waitUntil(5_000) { compose.onAllNodes(thanks).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(thanks).performClick()
                compose.waitUntil(5_000) { moments.any { it is CampMoment.Thanked } }
                assertEquals(listOf("❤️"), floated)
            } finally {
                heard.cancel()
            }
        }
    }

    @Test
    fun theDedicationChipIsTheSongReallyPlayingsOnceTheCampWalksOnWithoutANewState() {
        // 4.5 (design 3.2): a member walks on to the next song at its time, as the Camp queue does; Kit sends no new state.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        val wren = CampMember("Wren", CampMemberState.LISTENING, "s-wren")
        fun bell(to: String?) = CampSong(CardSong("Brass Bell", "Kit Calloway", null, 180_000), "h-bell", "s-wren", dedication = to?.let { CampDedication(it) })
        inTheAppsCamp(listOf(kit)) {
            // Paper Lantern, for Wren from Kit, ended 10 s ago.
            fun walked(next: CampSong) = member.copy(state = state.copy(serverMs = System.currentTimeMillis() - 210_000, by = "s-kit", dedication = CampDedication("s-wren"), next = listOf(next), members = state.members + wren))
            camp(walked(bell("s-auk")))
            compose.setContent { Shell(1f) { Column(Modifier.width(360.dp)) { rememberHuddleState()?.let { CampDedicationChip(rememberCampView(), it); CampAddedFace(rememberCampView(), it, Modifier) } } } }
            val forYou = activity.getString(R.string.camp_dedicates_you, "Kit")
            val forAuk = activity.getString(R.string.camp_dedicated, "Auk", activity.getString(R.string.camp_you))
            compose.waitUntil(5_000) { listOf(forYou, forAuk).any { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() } }
            compose.onNodeWithText(forYou).assertDoesNotExist()
            compose.onNodeWithText(forAuk).assertExists()
            // Who added the song walked on to: Wren, this phone (Opus r1 P3-3).
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_added_by_you)).assertExists()
            camp(walked(bell(null)))
            compose.onNodeWithText(forAuk).assertDoesNotExist()
            compose.onNodeWithText(forYou).assertDoesNotExist()
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_added_by_you)).assertExists()
        }
    }

    @Test
    fun withADedicatedSongOfWrensStillToComeThePickSheetOffersNoDedicationAndAddAddsTheSong() {
        // 4.5 (design 2.3): one dedication at a time; the app's Camp would refuse a second, and the Add with it.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val noted = NotedPlayer()
        shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        val cards = listOf(ReadCard("c1", "f-kit", opened = false, songs = listOf(song("Music/Made up/$TITLE"))))
        val waiting = CampSong(CardSong("Brass Bell", "Kit Calloway", null, 180_000), "h-bell", "s-wren", dedication = CampDedication("s-auk"))
        inTheAppsCamp(listOf(friend)) {
            camp.attach(noted)
            camp(hosting.copy(state = state.copy(next = listOf(waiting))))
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            compose.runOnIdle { playCards(activity, activity.lifecycleScope, toasts, activity.resources, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.remove_cancel))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(activity.getString(R.string.camp_dedicate_to)).assertDoesNotExist()
            compose.onNode(hasText(activity.getString(R.string.camp_add)) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(10_000) { noted.next.isNotEmpty() }
            assertTrue(noted.next.single().path.endsWith(TITLE))
        }
    }

    @Test
    fun aSecondDedicationTheAppsCampRefusesGoesInWithoutItAndSaysOneAtATime() {
        // 4.5 (design 2.3): Wren's first is on its way to Kit, not in Kit's state yet, so the sheet still offers one.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        // No space in its name, so the hash NotedPlayer makes of it is one a message carries.
        val cards = listOf(ReadCard("c1", "f-kit", opened = false, songs = listOf(song("Music/Made up/Brass-Bell.mp3"))))
        inTheAppsCamp(listOf(kit)) {
            camp.attach(NotedPlayer())
            camp(member.copy(campId = CAMP_ID, state = state.copy(campId = CAMP_ID, membersAdd = true), keep = false))
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            val said = (1..2).map {
                toasts.current?.dismiss()
                compose.runOnIdle { playCards(activity, activity.lifecycleScope, toasts, activity.resources, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.remove_cancel))).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(hasText("Auk") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo().performClick()
                compose.onNode(hasText(activity.getString(R.string.camp_add)) and hasClickAction()).performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    toasts.current != null
                }
                toasts.current?.toast?.text
            }
            assertEquals(listOf(activity.getString(R.string.camp_added, "Brass-Bell.mp3"), activity.getString(R.string.camp_dedicate_one, "Brass-Bell.mp3")), said)
            assertEquals(2, sentTo(kit).count { it is Message.CampSignal && it.type == CampSignalType.ADD })
        }
    }

    @Test
    fun aDoubleTapOnTheSuggestionBannersAddAnswersOnlyTheSuggestionItShows() {
        // 4.5 (design 2.4 and 5.3): Camp.answerSuggestion answers the first listed, so a second tap before the banner shows
        // Tide Bell would add it too, for everyone.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val bell = CampSuggestion("sg-1", "f-auk", "Auk", CampSong(CardSong("Brass Bell", "Kit Calloway", null, 180_000), "h-bell"))
        val tide = CampSuggestion("sg-2", "f-kit", "Kit", CampSong(CardSong("Tide Bell", "Rook Ellery", null, 190_000), "h-tide"))
        compose.setContent { Shell(1f) { CampBars() } }
        camp(hosting.copy(suggestions = listOf(bell, tide)))
        val add = compose.onNode(hasText(activity.getString(R.string.lib_add)) and hasClickAction())
        // Both taps before the next frame: a touch moves the test clock on, a click action does not.
        val click = add.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread {
            click()
            click()
        }
        compose.waitUntil(5_000) { camp.view.value.suggestions.size < 2 }
        compose.waitForIdle()
        assertEquals(listOf(tide), camp.view.value.suggestions)
        compose.onNodeWithText(activity.getString(R.string.camp_suggests, "Kit", "Tide Bell")).assertExists()
        // The next one shown has its own answer.
        add.performClick()
        compose.waitUntil(5_000) { camp.view.value.suggestions.isEmpty() }
    }

    @Test
    fun aSkipAskThatDoesNotGetThroughSaysSoAndSkipStaysLive() {
        // 4.5 (design 2.5): Kit's key is not readable, so the ask is never sent and Kit never hears it; Wren may ask again.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "not a key", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        var open by mutableStateOf(true)
        inTheAppsCamp(listOf(kit)) {
            camp(member.copy(campId = CAMP_ID, state = state.copy(campId = CAMP_ID, serverMs = System.currentTimeMillis())))
            compose.setContent {
                Shell(1f) {
                    Box(Modifier.size(360.dp, 640.dp)) { CampReactionPicker(rememberCampView(), social = true, open, more = false, {}, { open = false }, Modifier) }
                }
            }
            val skip = activity.getString(R.string.camp_cue_skip)
            compose.onNodeWithText(skip).performScrollTo().performClick()
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current != null
            }
            assertEquals("Your skip didn't reach Kit. Hit it again 🤘", toasts.current?.toast?.text)
            open = true
            compose.onNodeWithText(skip).performScrollTo().assertIsEnabled()
        }
    }

    @Test
    fun skipAsksOnceForTheSongReallyPlayingAndIsLiveAgainOnceTheCampWalksOnWithoutANewState() {
        // 4.5 (design 2.5): two taps in one frame ask once; the Camp counts asks by its place, so Skip? does too.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        var open by mutableStateOf(true)
        fun asks() = sentTo(kit).count { it is Message.CampSignal && it.type == CampSignalType.ASK_SKIP }
        inTheAppsCamp(listOf(kit)) {
            // Paper Lantern ends in 10 s on the Camp's clock, then Brass Bell.
            camp(member.copy(campId = CAMP_ID, state = state.copy(campId = CAMP_ID, serverMs = HuddleGraph.camp(activity).serverNow()!! - 190_000, next = listOf(CampSong(CardSong("Brass Bell", "Kit Calloway", null, 180_000), "h-bell")))))
            compose.setContent {
                Shell(1f) {
                    Box(Modifier.size(360.dp, 640.dp)) { CampReactionPicker(rememberCampView(), social = true, open, more = false, {}, { open = false }, Modifier) }
                }
            }
            val skip = activity.getString(R.string.camp_cue_skip)
            val click = compose.onNodeWithText(skip).performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            compose.runOnUiThread {
                click()
                click()
            }
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                asks() == 1
            }
            compose.waitForIdle()
            assertNull("no second ask, nor a word that it failed", toasts.current)
            open = true
            compose.onNodeWithText(skip).performScrollTo().assertIsNotEnabled()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
            compose.mainClock.advanceTimeBy(11_000)
            compose.onNodeWithText(skip).performScrollTo().assertIsEnabled()
            assertEquals(1, asks())
        }
    }

    @Test
    fun aRotationWhileSkipAsksLeavesItLiveForTheAskNeverMade() {
        // 4.5 (design 2.5): the screen rebuilt mid-ask ends the ask unsent; only an ask that went keeps Skip? grey.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        // Held, so the ask waits at the Camp's lock until the rebuilt screen has cancelled it.
        val lock = Camp::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(HuddleGraph.camp(activity)) as Mutex
        inTheAppsCamp(listOf(kit)) {
            camp(member.copy(campId = CAMP_ID, state = state.copy(campId = CAMP_ID, serverMs = System.currentTimeMillis())))
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                Shell(1f) {
                    Box(Modifier.size(360.dp, 640.dp)) { CampReactionPicker(rememberCampView(), social = true, open = true, more = false, {}, {}, Modifier) }
                }
            }
            val skip = activity.getString(R.string.camp_cue_skip)
            runBlocking { lock.lock() }
            try {
                compose.onNodeWithText(skip).performScrollTo().performClick()
                compose.onNodeWithText(skip).performScrollTo().assertIsNotEnabled()
                restoration.emulateSavedInstanceStateRestore()
                compose.onNodeWithText(skip).performScrollTo().assertIsEnabled()
            } finally {
                lock.unlock()
            }
            compose.waitForIdle()
            assertEquals(0, sentTo(kit).count { it is Message.CampSignal && it.type == CampSignalType.ASK_SKIP })
        }
    }

    @Test
    fun aSongOfUnknownLengthIsReadOnceNotOverAndOverWhileItPlays() {
        // 4.5 (design 3.2): campPlace plays such a song on until a new state says more; there is no end to wake for.
        var reads = 0
        inTheAppsCamp {
            val unknown = state.copy(serverMs = System.currentTimeMillis(), song = lantern.copy(durationMs = 0))
            compose.mainClock.autoAdvance = false
            compose.setContent {
                Shell(1f) {
                    rememberCampPlaying(unknown)
                    SideEffect { reads++ }
                }
            }
            repeat(30) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                compose.mainClock.advanceTimeBy(100)
            }
            compose.mainClock.autoAdvance = true
        }
        assertTrue("composed $reads times in 3 s", reads <= 3)
    }

    @Test
    fun aRotationWhileTheClosingLineRainsStillOpensTheRecapAtOnceAndSaysTheCampEndedOnce() {
        // 4.5 (design 3.8): in the player the recap waits for the rain; a screen rebuilt meanwhile opens it at once.
        val activity = compose.activity
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-1", now - 600_000, hosted = false, endedAt = null, lastSeen = now)) })
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        camp(member)
        camp(member.copy(phase = CampPhase.ENDED))
        compose.waitUntil(10_000) { toasts.current?.toast?.text == activity.getString(R.string.camp_ended_by, "Kit") }
        val ended = toasts.current
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(10_000) { FullScreen.CampRecap("camp-1") in nav.state.views }
        assertEquals(listOf(FullScreen.Player, FullScreen.CampRecap("camp-1")), nav.state.views)
        assertTrue("said once", toasts.current == null || toasts.current === ended)
    }

    @Test
    fun aRecapNotYetHereAsTheCampEndsIsLookedForOnceMoreAndItsCardShows() {
        // 4.5 (design 3.8): the Camp's first look may not be written yet as it ends (CampLog's watch writes it); the card
        // and the recap over the player (CampHost) look again once.
        val activity = compose.activity
        compose.setContent { Shell(1f) { CampCardHost(Modifier, start = true) } }
        camp(CampView(CampPhase.ENDED, "camp-late", "f-kit", "Kit"))
        // A second of the clock: the card has looked, and found none.
        repeat(10) {
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(100)
        }
        assertTrue(compose.onAllNodesWithText("CAMP ENDED").fetchSemanticsNodes().isEmpty())
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-late", now - 600_000, hosted = false, endedAt = now, lastSeen = now)) })
        compose.waitUntil(10_000) { compose.onAllNodesWithText("CAMP ENDED").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aPlayerRebuiltAfterTheProcessEndedInTheRainOpensTheRecapOnce() {
        // 4.5 (design 3.8): a new process starts the app's Camp at NONE; the recap the rain was waiting for still opens.
        val activity = compose.activity
        fun walk(ms: Int) = repeat(ms / 100) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(100)
        }
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        // No id as it plays, so no visit in the log (watchCamp): the old screen's look still waits as it is rebuilt.
        camp(member.copy(campId = null))
        compose.mainClock.autoAdvance = false
        camp(member.copy(campId = "camp-gone", phase = CampPhase.ENDED))
        walk(500)
        assertEquals(activity.getString(R.string.camp_ended_by, "Kit"), toasts.current?.toast?.text)
        camp(CampView())
        walk(500)
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-gone", System.currentTimeMillis() - 600_000, hosted = false, endedAt = null, lastSeen = System.currentTimeMillis())) })
        // A rebuilt screen composes only on frames the test clock gives it.
        compose.mainClock.autoAdvance = true
        restoration.emulateSavedInstanceStateRestore()
        compose.mainClock.autoAdvance = false
        // Past the rain, so a second opening would show too.
        walk(4_000)
        assertEquals(listOf(FullScreen.Player, FullScreen.CampRecap("camp-gone")), nav.state.views)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aRecapNotYetHereAsTheCampEndsInThePlayerSaysWhoEndedItAtOnceSurvivesARotationAndOpensAsTheRainEnds() {
        // 4.5 (design 3.8): the late look takes the rain's time, so the recap opens as it ends, not a rain later. A Camp
        // with no id yet as it plays leaves no visit in the log (watchCamp) for the end to find.
        val activity = compose.activity
        fun walk(ms: Int) = repeat(ms / 100) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(100)
        }
        fun keep(campId: String) = assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit(campId, System.currentTimeMillis() - 600_000, hosted = false, endedAt = null, lastSeen = System.currentTimeMillis())) })
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        camp(member.copy(campId = null))
        compose.mainClock.autoAdvance = false
        camp(member.copy(campId = "camp-slow", phase = CampPhase.ENDED))
        walk(1_000)
        assertEquals(activity.getString(R.string.camp_ended_by, "Kit"), toasts.current?.toast?.text)
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
        keep("camp-slow")
        // A rebuilt screen composes only on frames the test clock gives it.
        compose.mainClock.autoAdvance = true
        restoration.emulateSavedInstanceStateRestore()
        walk(500)
        assertEquals(listOf(FullScreen.Player, FullScreen.CampRecap("camp-slow")), nav.state.views)
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { nav.close(FullScreen.CampRecap("camp-slow")) }
        camp(member.copy(campId = null))
        walk(200)
        camp(member.copy(campId = "camp-slow-2", phase = CampPhase.ENDED))
        walk(1_000)
        keep("camp-slow-2")
        walk(2_000)
        assertEquals(listOf(FullScreen.Player, FullScreen.CampRecap("camp-slow-2")), nav.state.views)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aRecapWaitingAsTheCampEndedWithThePlayerShutNeverOpensOnceTheNextCampIsJoinedNorAsThatOneEnds() {
        // 4.5 (design 3.8): the end's look is cut short by joining Camp B; nothing of Camp A opens, on a rotation in B nor
        // as B ends.
        val activity = compose.activity
        fun walk(ms: Int) = repeat(ms / 100) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(100)
        }
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        // No id as it plays, so no visit in the log (watchCamp) and the end's look waits.
        camp(member.copy(campId = null))
        compose.mainClock.autoAdvance = false
        camp(member.copy(campId = "camp-a", phase = CampPhase.ENDED))
        walk(500)
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-a", System.currentTimeMillis() - 600_000, hosted = false, endedAt = null, lastSeen = System.currentTimeMillis())) })
        camp(member.copy(campId = "camp-b"))
        walk(500)
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        compose.mainClock.autoAdvance = true
        restoration.emulateSavedInstanceStateRestore()
        compose.mainClock.autoAdvance = false
        // Past the rain, so a recap of Camp A would have opened.
        walk(4_000)
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
        // Camp B's end opens Camp B's recap, not the one Camp A left waiting.
        camp(member.copy(campId = "camp-b", phase = CampPhase.ENDED))
        walk(4_000)
        assertEquals(listOf(FullScreen.Player, FullScreen.CampRecap("camp-b")), nav.state.views)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aRecapWaitingWithThePlayerShutIsDroppedOnceThePlayerOpensAndShutsWithoutIt() {
        // 4.5 (design 3.8): the player came and went without the recap, so its moment is gone; a later rotation opens nothing.
        val activity = compose.activity
        fun walk(ms: Int) = repeat(ms / 100) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(100)
        }
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        // No id as it plays, so no visit in the log (watchCamp) and the end's look waits.
        camp(member.copy(campId = null))
        compose.mainClock.autoAdvance = false
        camp(member.copy(campId = "camp-shut", phase = CampPhase.ENDED))
        walk(500)
        // Gone from this phone while its recap is still being looked for: the id waits.
        camp(CampView())
        walk(500)
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-shut", System.currentTimeMillis() - 600_000, hosted = false, endedAt = null, lastSeen = System.currentTimeMillis())) })
        // Nothing waits on the clock now; each step composes before the next.
        compose.mainClock.autoAdvance = true
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        compose.waitForIdle()
        compose.runOnUiThread { nav.close(FullScreen.Player) }
        compose.waitForIdle()
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        restoration.emulateSavedInstanceStateRestore()
        compose.mainClock.autoAdvance = false
        walk(4_000)
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aMemberWhoShutsThePlayerInTheRainIsOfferedTheRecapOnTheToastInstead() {
        // 4.5 (design 3.8, lead decision 23): the player gone by the rain's end, See the recap rides the toast.
        val activity = compose.activity
        fun walk(ms: Int) = repeat(ms / 100) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(100)
        }
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-rain", now - 600_000, hosted = false, endedAt = null, lastSeen = now)) })
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        camp(member.copy(campId = "camp-rain"))
        compose.mainClock.autoAdvance = false
        camp(member.copy(campId = "camp-rain", phase = CampPhase.ENDED))
        walk(500)
        assertEquals(activity.getString(R.string.camp_ended_by, "Kit"), toasts.current?.toast?.text)
        compose.runOnUiThread { nav.close(FullScreen.Player) }
        walk(3_000)
        assertEquals(activity.getString(R.string.camp_ended_recap), toasts.current?.toast?.text)
        assertEquals(activity.getString(R.string.camp_see_recap), toasts.current?.toast?.action)
        assertEquals(emptyList<FullScreen>(), nav.state.views)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aRecapWaitingFromACampsEndNeverOpensAsAnotherCampIsJoiningOrInvitesThePhoneInThePlayer() {
        // 4.5 (design 3.8): JOINING and an invite are another Camp on its way, as LISTENING is.
        val activity = compose.activity
        fun walk(ms: Int) = repeat(ms / 100) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(100)
        }
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        listOf(CampView(CampPhase.JOINING, "camp-b", "f-kit", "Kit") to "camp-j", CampView(CampPhase.INVITED) to "camp-i").forEach { (next, campId) ->
            compose.mainClock.autoAdvance = true
            // No id as it plays, so no visit in the log (watchCamp) and the end's look waits.
            camp(member.copy(campId = null))
            compose.mainClock.autoAdvance = false
            camp(member.copy(campId = campId, phase = CampPhase.ENDED))
            walk(500)
            assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit(campId, System.currentTimeMillis() - 600_000, hosted = false, endedAt = null, lastSeen = System.currentTimeMillis())) })
            compose.mainClock.autoAdvance = true
            compose.runOnUiThread { nav.show(FullScreen.Player) }
            compose.waitForIdle()
            // In the player as the next Camp comes, then a rotation in it.
            compose.mainClock.autoAdvance = false
            camp(next)
            walk(500)
            compose.mainClock.autoAdvance = true
            restoration.emulateSavedInstanceStateRestore()
            compose.mainClock.autoAdvance = false
            walk(4_000)
            assertEquals("at ${next.phase}", listOf<FullScreen>(FullScreen.Player), nav.state.views)
            compose.runOnUiThread { nav.close(FullScreen.Player) }
        }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aRotationInTheLateLookWithThePlayerShutOffersTheRecapOnceAndNeverOpensItLater() {
        // 4.5 (design 3.8): the rebuilt screen finishes the shut player's offer, then the id is gone.
        val activity = compose.activity
        fun walk(ms: Int) = repeat(ms / 100) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(100)
        }
        // The look held until the screen is rebuilt, however slow the machine.
        val graph = HuddleGraph::class.java.getDeclaredField("campLog").apply { isAccessible = true }
        val real = HuddleGraph.campLog(activity)
        val looked = CompletableDeferred<Unit>()
        graph.set(HuddleGraph, object : CampLog by real {
            override suspend fun recapOf(campId: String) = looked.await().let { real.recapOf(campId) }
        })
        try {
            val nav = Navigator(NavState.start(DockTab.LIBRARY))
            val restoration = StateRestorationTester(compose)
            restoration.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
            camp(member.copy(campId = "camp-late"))
            compose.mainClock.autoAdvance = false
            camp(member.copy(campId = "camp-late", phase = CampPhase.ENDED))
            walk(500)
            assertNull(toasts.current?.toast?.text)
            compose.mainClock.autoAdvance = true
            restoration.emulateSavedInstanceStateRestore()
            looked.complete(Unit)
            compose.mainClock.autoAdvance = false
            walk(1_000)
            val offered = toasts.current
            assertEquals(activity.getString(R.string.camp_ended_recap), offered?.toast?.text)
            assertEquals(activity.getString(R.string.camp_see_recap), offered?.toast?.action)
            walk(1_000)
            assertTrue("offered once", toasts.current === offered)
            compose.runOnUiThread { offered?.dismiss() }
            compose.mainClock.autoAdvance = true
            compose.runOnUiThread { nav.show(FullScreen.Player) }
            compose.waitForIdle()
            restoration.emulateSavedInstanceStateRestore()
            compose.mainClock.autoAdvance = false
            walk(4_000)
            assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
            compose.mainClock.autoAdvance = true
        } finally {
            graph.set(HuddleGraph, real)
        }
    }

    @Test
    fun anAskThatWentKeepsSkipGreyOnARebuiltScreen() {
        // 4.5 (design 2.5): one Skip? a song; the screen rebuilt after it went does not offer a second.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        inTheAppsCamp(listOf(kit)) {
            camp(member.copy(campId = CAMP_ID, state = state.copy(campId = CAMP_ID, serverMs = System.currentTimeMillis())))
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                Shell(1f) {
                    Box(Modifier.size(360.dp, 640.dp)) { CampReactionPicker(rememberCampView(), social = true, open = true, more = false, {}, {}, Modifier) }
                }
            }
            val skip = activity.getString(R.string.camp_cue_skip)
            compose.onNodeWithText(skip).performScrollTo().performClick()
            compose.waitUntil(10_000) { sentTo(kit).any { it is Message.CampSignal && it.type == CampSignalType.ASK_SKIP } }
            compose.waitForIdle()
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText(skip).performScrollTo().assertIsNotEnabled()
        }
    }
}
