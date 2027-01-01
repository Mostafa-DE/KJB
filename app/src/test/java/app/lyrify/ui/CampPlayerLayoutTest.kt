package app.lyrify.ui

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.icu.text.ListFormatter
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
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
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLink
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampAsk
import app.lyrify.huddle.CampClock
import app.lyrify.huddle.CampCopy
import app.lyrify.huddle.CampCue
import app.lyrify.huddle.CampFollower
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CompletableDeferred
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddlePush
import app.lyrify.huddle.HuddleStorage
import app.lyrify.huddle.HuddleCrypto
import app.lyrify.huddle.HuddleServer
import app.lyrify.huddle.Invites
import app.lyrify.huddle.Kind
import app.lyrify.huddle.PhoneNotices
import app.lyrify.huddle.PostAnswer
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.Timeline
import org.jetbrains.compose.resources.getString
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
import androidx.compose.runtime.State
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
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpRect
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertCountEquals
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
import app.lyrify.library.Deleted
import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.library.albumKey
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.assertHasClickAction
import androidx.lifecycle.Lifecycle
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
import app.lyrify.huddle.CampInvite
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
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.huddle.StepOut
import app.lyrify.player.AbPart
import app.lyrify.player.CampCall
import app.lyrify.player.CampPlayerNow
import app.lyrify.player.CampTurns
import app.lyrify.player.PausedBy
import app.lyrify.player.PlaybackService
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
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.HuddlePhotos
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.swipeDown
import app.lyrify.huddle.CampMeet
import app.lyrify.huddle.CampSaid
import app.lyrify.huddle.MeetState
import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import app.lyrify.huddle.KeepAnswer
import app.lyrify.huddle.SongFilesPort
import app.lyrify.player.PlayerUiPort
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CampRecap

/**
 * The Camp's player as the owner's two-phone test on 4.2 r4 asked (fx5): the Campfire header is one compact bar (the
 * cover was a small tile under it and "Lyrics" broke into "Lyri / cs"), the player's chrome in a Camp takes no more
 * height than outside one so the cover keeps its size, the Lyrics chip stays on one line, the heart and Add to are back
 * for the host and a member (on the member's own copy, waiting while a song file still arrives), and a member is told
 * once that Camp songs come to their phone. Since fx10 (the owner's 4.2 r7) the Camp's player is the player's own layout:
 * its header in the top bar's slot, its row icons only, so the cover and everything under it sit where they do out of a
 * Camp; and the queue's handle is the dash alone. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class CampPlayerLayoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val toasts = ToastState()

    private val names = listOf("Auk", "Ouzel", "Linnet", "Junco", "Tern", "Skua")

    /** The host's faces: you, then [guests] members. */
    private fun faces(guests: Int) = listOf(CampFace("Wren", "s-wren", you = true, host = true, away = false)) +
        names.take(guests).map { CampFace(it, "f-$it", you = false, host = false, away = false) }

    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)

    private val friend = Friend("f-auk", "Auk", "o-auk", "i-auk", "ok", "ik", "j-auk", addedAt = 1, self = "s-auk", level = 2)

    /** Each test's own Camp: the app's Camp lives on past a test, and a leave the last one left behind finds another here. */
    private val campId = "camp-${UUID.randomUUID()}"

    private val state = Message.CampState("s1", 0, campId, 1, 1_000, 0, true, lantern, "h-lantern", members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk")))
    private val hosting = CampView(CampPhase.HOSTING, campId, null, "Wren", state, ownQueue = true)
    private val member = CampView(CampPhase.LISTENING, campId, "f-kit", "Kit", state)

    /** [member] with Wren let control: "You and others" shows once Huddle's state reached the screen: it needs Wren's own self from it. */
    private val memberInControl = member.copy(state = state.copy(members = state.members + CampMember("Wren", CampMemberState.LISTENING, "s-wren", controls = true)))

    /** Waits until [what] is on screen: for what needs Huddle's state, which comes after the first frame. */
    private fun shows(what: SemanticsMatcher, unmerged: Boolean = false) = compose.waitUntil("${what.description} shows", 10_000) { compose.onAllNodes(what, unmerged).fetchSemanticsNodes().isNotEmpty() }

    private fun ui(path: String): PlayerUi {
        val book = QueueBook().play(listOf(SongRef(path)), 0, QueueSource(SourceKind.CAMP, campId, "Kit"), now = 1).book
        return playerUi(book, Repeat.OFF, place = null, Transport(), library = null, now = 0)!!
    }

    private val own = "/storage/emulated/0/Music/Made up/Paper Lantern.mp3"

    /** A Camp song saved from a temporary copy (fx14), in the kjb folder. */
    private val saved = "/storage/emulated/0/Music/kjb/Kit Calloway - Paper Lantern.mp3"

    private val songs = listOf(TITLE, NEXT, "Cedar Moss.mp3").map { SongRef("/storage/emulated/0/Music/Made up/$it") }

    private var fontScale by mutableStateOf(1f)

    @Test
    fun theCampHeaderIsOneBarOfAtMost64DpWithOneOrSixGuestsAtFontOneAndOneAndAHalf() {
        var shown by mutableStateOf(1f to 1)
        compose.setContent {
            val (scale, guests) = shown
            Shell(scale) {
                key(shown) {
                    Box(Modifier.width(360.dp).testTag(BAND)) {
                        CampBand(sharedWords("camp_yours"), CampSync.Live(guests + 1), sharedWords("camp_control_you"), "", faces(guests), onClose = {}, onSettings = {}, onMembers = {})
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
                    CampBand(sharedWords("camp_yours"), CampSync.Live(7), sharedWords("camp_control_you"), "", faces(6), onClose = {}, onSettings = {}, onMembers = {})
                }
            }
        }
        for (words in listOf(sharedWords("camp_yours"), sharedWords("camp_sync_live", 7))) {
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
                val who = sharedWords("camp_control_you")
                full = rememberTextMeasurer().measure(who, MaterialTheme.typography.bodySmall).size.width.toFloat()
                val (width, guests) = shown
                key(shown) {
                    Box(Modifier.width(width)) {
                        CampBand(sharedWords("camp_yours"), CampSync.Live(guests + 1, "Auk".takeIf { guests == 1 }), who, "", faces(guests), onClose = {}, onSettings = {}, onMembers = {})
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
        compose.onNodeWithContentDescription(sharedWords("camp_control_you"), substring = true).assertExists()
    }

    @Test
    fun theFacesOpenWhoIsInTheCampByATapOrTalkBackAnd48DpToTouch() {
        // The owner's 4.3 ask (cm1): the faces were only a sign, with nothing to open.
        var opened = 0
        compose.setContent {
            Shell(1f) {
                Box(Modifier.width(360.dp)) {
                    CampBand(sharedWords("camp_yours"), CampSync.Live(2, "Auk"), sharedWords("camp_control_you"), "", faces(1), onClose = {}, onSettings = {}, onMembers = { opened++ })
                }
            }
        }
        val faces = compose.onNodeWithTag(CAMP_FACES_TAG)
        val node = faces.fetchSemanticsNode()
        assertEquals(Role.Button, node.config.getOrNull(SemanticsProperties.Role))
        assertEquals(sharedWords("camp_members_see"), node.config.getOrNull(SemanticsActions.OnClick)?.label)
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
        compose.onNodeWithText(sharedWords("camp_members")).assertExists()
        val host = activity.getString(R.string.camp_host)
        val you = activity.getString(R.string.camp_you)
        val listening = sharedWords("camp_listening")
        // Getting the song: yours as this phone knows it, a member's as the host lists them.
        val getting = sharedWords("camp_getting_song")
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
    fun whoIsInTheCampOpensOnTheHostsPhoneAndAMembersFromTheAppsCamp() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Moss", CampMemberState.STEPPED_OUT, "s-moss"))
        val activity = compose.activity
        camp(hosting.copy(state = state.copy(members = members)))
        compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.Members) {} } }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("camp_members")).assertExists()
        compose.onNode(hasText("Auk") and hasText(sharedWords("camp_listening"))).assertExists()
        compose.onNode(hasText("Moss") and hasText(activity.getString(R.string.camp_away))).assertExists()
        // You host: your row says so.
        compose.onNodeWithText("${activity.getString(R.string.camp_host)} · ${activity.getString(R.string.camp_you)} · ${sharedWords("camp_listening")}", useUnmergedTree = true).assertExists()
        // A member's phone: Kit hosts; waiting for Kit is no Away (tl3), its own Pause or music is.
        camp(member.copy(state = state.copy(members = members), waiting = true))
        compose.onNode(hasText("Kit") and hasText("${activity.getString(R.string.camp_host)} · ${activity.getString(R.string.camp_away)}")).assertDoesNotExist()
        camp(member.copy(state = state.copy(members = members), hostAway = true))
        compose.onNode(hasText("Kit") and hasText("${activity.getString(R.string.camp_host)} · ${activity.getString(R.string.camp_away)}")).assertExists()
        compose.onNode(hasText("Auk") and hasText(sharedWords("camp_listening"))).assertExists()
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
                        CampBand(sharedWords("camp_yours"), CampSync.Live(7), sharedWords("camp_control_you"), "", faces(6), onClose = {}, onSettings = {}, onMembers = {})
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
        val words = sharedWords("player_lyrics_chip")
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        // On 4.2 r4 it broke into "Lyri / cs" over the Camp's small cover.
        assertEquals(1, results.single().lineCount)
        // Laid out whole: as wide as the word, nothing cut (the chip may reach past a cover too small for it).
        val laid = results.single()
        assertFalse(laid.isLineEllipsized(0))
        assertEquals(laid.multiParagraph.intrinsics.maxIntrinsicWidth, laid.size.width.toFloat(), 1f)
        // 48 dp to touch (Grok review of fx5).
        val chip = compose.onNodeWithContentDescription(sharedWords("player_show_lyrics")).fetchSemanticsNode().touchBoundsInRoot
        assertTrue("the chip is ${chip.height} px tall to touch", chip.height >= 48 * compose.activity.resources.displayMetrics.density - 0.5f)
    }

    @Test
    fun theHostsCampRowIsEndQueueHeartAddASongAndMoreWithEndFirstAwayFromNextAndSkip() {
        var more: SongRef? = null
        var ended = 0
        compose.setContent { Shell(1f) { Box(Modifier.width(312.dp)) { CampRow(hosting, ui(own), onQueue = {}, onLibrary = {}, onMore = { more = it }, onEnd = { ended++ }) } } }
        val activity = compose.activity
        // fx5 (items 5, 6): no "Camp" (the header's gear opens Camp settings); End first, on the side away from Next and skip.
        val order = listOf(sharedWords("camp_end"), sharedWords("player_queue"), activity.getString(R.string.lib_favourite_song), activity.getString(R.string.camp_add_song), sharedWords("player_more"))
        val lefts = order.map { words -> compose.onNode(hasText(words) or hasContentDescription(words)).getBoundsInRoot().left }
        assertEquals(lefts.sorted(), lefts)
        compose.onNodeWithContentDescription(activity.getString(R.string.lib_favourite_song)).performClick()
        compose.waitUntil(10_000) { runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == own } }
        compose.onNodeWithContentDescription(sharedWords("player_more")).performClick()
        compose.onNodeWithContentDescription(sharedWords("camp_end")).performClick()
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
        compose.onNodeWithContentDescription(sharedWords("player_more")).performClick()
        compose.runOnIdle { assertEquals(own, more?.path) }
        // The host's copy still arriving: both wait, and say why, TalkBack too.
        more = null
        playing = "${SongFiles.SCHEME}://file-9"
        compose.waitForIdle()
        val wait = sharedWords("camp_wait_download")
        assertEquals("the heart and More", 2, compose.onAllNodes(hasContentDescription(wait) and hasClickAction()).fetchSemanticsNodes().size)
        compose.onAllNodes(hasContentDescription(wait)).onFirst().performClick()
        compose.waitUntil(5_000) { toasts.current?.toast?.text == wait }
        assertEquals("a song still to come shows the download icon", Toast(wait, R.drawable.ic_download), toasts.current?.toast)
        compose.onAllNodes(hasContentDescription(wait))[1].performClick()
        compose.runOnIdle { assertNull(more) }
        assertFalse(runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == playing })
        // Leave asks nothing first: one tap leaves the app's Camp, and says so (only a Camp left says so, K7).
        inTheAppsCamp {
            camp(member)
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_leave)).performClick()
            compose.waitUntil(5_000) {
                // Leave runs on the activity's scope, handed back through the main looper (as player() waits).
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == activity.getString(R.string.camp_left)
            }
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
        val notSaved = sharedWords("camp_not_saved_room")
        assertEquals("the heart and More", 2, compose.onAllNodes(hasContentDescription(notSaved) and hasClickAction()).fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription(sharedWords("camp_wait_download")).assertDoesNotExist()
        compose.onAllNodes(hasContentDescription(notSaved)).onFirst().performClick()
        compose.waitUntil(5_000) { toasts.current?.toast?.text == notSaved }
        assertEquals(Toast(notSaved, R.drawable.ic_info), toasts.current?.toast)
        compose.onAllNodes(hasContentDescription(notSaved))[1].performClick()
        compose.runOnIdle { assertNull(more) }
        assertFalse(runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == playing })
    }

    @Test
    fun addToTheCampsToastSaysTheOneSongsTitleHowManyWentOrThatItOrTheyCouldNotGoInKjbsWords() {
        // Each branch read through compose resources as the toast shows it, the words :app's own strings said (U2d0b-2).
        assertEquals("Paper Lantern is in the Camp queue", runBlocking { campAddedWords(true, 1, "Paper Lantern") })
        assertEquals("Added 3 songs to the Camp", runBlocking { campAddedWords(true, 3, "") })
        assertEquals("Added 1234 songs to the Camp", runBlocking { campAddedWords(true, 1_234, "Paper Lantern") })
        assertEquals("Couldn't add it to the Camp", runBlocking { campAddedWords(false, 1, "Paper Lantern") })
        assertEquals("Couldn't add them to the Camp", runBlocking { campAddedWords(false, 3, "") })
    }

    @Test
    fun whyAddCannotTakeTheSongsAtOnceSaysTheMostOrTheHostsKjb() {
        var words = emptyMap<CampAddLimit, String>()
        compose.setContent { Shell(1f) { words = CampAddLimit.entries.associateWith { campAddLimitWords(it, "Auk") } } }
        compose.runOnIdle {
            assertEquals("Up to 10 songs at a time", words[CampAddLimit.TOO_MANY])
            assertEquals("Auk's KJB takes one song at a time", words[CampAddLimit.ONE_AT_A_TIME])
        }
    }

    @Test
    fun eachCampWaitSaysTodaysWords() {
        // U2d0b-2: campWaitWords gives a CampWait and campWaitText its words: those :app's strings said, and camp_not_sending, which is shared only.
        var words = emptyMap<CampWait, String>()
        compose.setContent { Shell(1f) { words = CampWait.entries.associateWith { campWaitText(it, "Kit") } } }
        compose.runOnIdle {
            assertEquals("Couldn't receive this song", words[CampWait.FAILED])
            assertEquals("This song expired", words[CampWait.EXPIRED])
            assertEquals("No room on your phone", words[CampWait.NO_ROOM])
            assertEquals("Host keeps it temporary", words[CampWait.TEMP_HOST])
            assertEquals("Save this song to keep it?", words[CampWait.SAVE_ASK])
            assertEquals("Available once downloaded", words[CampWait.DOWNLOAD])
            assertEquals("Not on your phone", words[CampWait.NOT_HERE])
            assertEquals("Kit isn't sending songs", words[CampWait.NOT_SENDING])
        }
    }

    @Test
    fun everyCampReasonFitsTheOneLineToastWholeAt360DpAndFont15() {
        // fx12 (the lead): the heart's reason was cut ("...It isn't sa..."). Measured with the toast's own text style; the
        // room is a 360 dp screen less the narrowest toast slot's sides (ScreenPadding) and the pill's 8 dp, 24 dp icon,
        // 8 dp gap and 16 dp end (Chrome.kt ToastPill).
        val reasons = listOf("camp_wait_download", "camp_not_saved_room", "huddle_file_failed", "huddle_file_expired", "camp_temp_host").map { sharedWords(it) }
        var widths = emptyMap<String, Float>()
        compose.setContent {
            Shell(1.5f) {
                val measurer = rememberTextMeasurer()
                val style = MaterialTheme.typography.bodyMedium
                val density = LocalDensity.current
                widths = reasons.associateWith { with(density) { measurer.measure(it, style).size.width.toDp().value } }
            }
        }
        val room = 360f - 2 * ScreenPadding.value - 8 - 24 - 8 - 16
        compose.runOnIdle {
            for ((reason, width) in widths) assertTrue("$reason: $width dp in $room dp", width <= room)
        }
    }

    @Test
    fun endOpensTheEndSheetWithEndForEveryone() {
        // 4.5 (design 3.7): the End sheet in place of "End Camp for everyone?".
        compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.End) {} } }
        val activity = compose.activity
        compose.onNodeWithText(sharedWords("camp_end_camp")).assertExists()
        compose.onNodeWithText(sharedWords("camp_end_all")).assertHasClickAction()
        // Nobody in the Camp to pass the mic to.
        compose.onNodeWithText(sharedWords("camp_pass_or")).assertDoesNotExist()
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
        fun button(words: String) = compose.onNode(hasText(words) and hasClickAction()).performScrollTo()
        for (words in listOf("camp_end_camp", "camp_end_line", "camp_end_recap")) compose.onNodeWithText(sharedWords(words)).assertExists()
        chip(sharedWords("camp_closing_show")).assertIsSelected()
        for (words in listOf(sharedWords("camp_closing_goodnight"), sharedWords("camp_closing_encore"), sharedWords("camp_closing_none"))) chip(words).assertIsNotSelected()
        val end = sharedWords("camp_end_all")
        button(end).performClick()
        chip(sharedWords("camp_closing_goodnight")).performClick()
        button(end).performClick()
        chip(sharedWords("camp_closing_none")).performClick()
        button(end).performClick()
        compose.runOnIdle { assertEquals(listOf("show", "goodnight", null), ended) }
        compose.onNodeWithText(sharedWords("camp_pass_or")).performScrollTo().assertExists()
        button(sharedWords("camp_pass_pick")).assertIsNotEnabled()
        chip(sharedWords("camp_bye_rock")).assertIsSelected()
        for (words in listOf("camp_bye_cheers", "camp_bye_peace", "camp_bye_night").map { sharedWords(it) } + sharedWords("camp_bye_none")) chip(words).assertIsNotSelected()
        chip("Auk").performClick()
        button(sharedWords("camp_pass_to", "Auk")).assertIsEnabled().performClick()
        chip(sharedWords("camp_bye_peace")).performClick()
        chip("Kit").performClick()
        button(sharedWords("camp_pass_to", "Kit")).performClick()
        chip(sharedWords("camp_bye_none")).performClick()
        button(sharedWords("camp_pass_to", "Kit")).performClick()
        compose.runOnIdle { assertEquals(listOf("f-auk" to "rock", "f-kit" to "peace", "f-kit" to null), passed) }
        // Section 10's words.
        assertEquals("Thank you, goodnight! 🤘", sharedWords("camp_closing_goodnight"))
        assertEquals("Pass the mic to Auk and leave", sharedWords("camp_pass_to", "Auk"))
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
        val add = compose.onNode(hasText(sharedWords("camp_add")) and hasClickAction())
        compose.onNodeWithText(sharedWords("camp_dedicate_to")).assertExists()
        compose.onNodeWithText(sharedWords("camp_dedicate_hint")).performScrollTo().assertExists()
        chip("Kit").assertIsNotSelected()
        chip("Auk").assertIsNotSelected()
        field.performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(sharedWords("camp_dedicate_first"), useUnmergedTree = true).assertExists()
        add.performScrollTo().performClick()
        chip("Auk").performClick().assertIsSelected()
        field.performScrollTo().assertIsEnabled()
        compose.onNodeWithText(sharedWords("camp_dedicate_note"), useUnmergedTree = true).assertExists()
        field.performTextInput("this solo is yours 🎸")
        add.performScrollTo().performClick()
        // A ZWJ family that would end past 60 characters stays out whole.
        field.performTextReplacement("a".repeat(55) + "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67")
        add.performScrollTo().performClick()
        chip("Auk").performClick().assertIsNotSelected()
        field.performScrollTo().assertIsNotEnabled()
        add.performScrollTo().performClick()
        chip("Kit").performClick()
        compose.onNode(hasText(sharedWords("camp_just_me")) and hasClickAction()).performScrollTo().performClick()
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
        assertEquals("Dedicate to… (optional)", sharedWords("camp_dedicate_to"))
        assertEquals("Add a note, like: this solo is yours 🎸", sharedWords("camp_dedicate_note"))
        assertEquals("Pick a friend first", sharedWords("camp_dedicate_first"))
        assertEquals("Everyone sees it when the song starts. It stays in the Camp recap.", sharedWords("camp_dedicate_hint"))
    }

    @Test
    fun aDedicationsNoteTakesAFamilyEndingAt60AndLeavesOneEndingAt61Out() {
        // Messages.CAMP_NOTE_MAX at the sheet's own field: a ZWJ family of 8 characters after 52, then after 53.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val picked = mutableListOf<CampDedication?>()
        val dedicate = mapOf("s-auk" to CampFace("Auk", "f-auk", you = false, host = false, away = false))
        compose.setContent { Shell(1f) { CampPickSheet("Harbour Bells", "Saltmarsh Choir", listOf(CampPick.ADD), "Kit", dedicate = dedicate, onPick = { _, dedication -> picked += dedication }, onDismiss = {}) } }
        val field = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))
        val add = compose.onNode(hasText(sharedWords("camp_add")) and hasClickAction())
        compose.onNode(hasText("Auk") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo().performClick()
        field.performScrollTo().performTextReplacement("a".repeat(52) + family)
        add.performScrollTo().performClick()
        field.performScrollTo().performTextReplacement("a".repeat(53) + family)
        add.performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(CampDedication("s-auk", "a".repeat(52) + family), CampDedication("s-auk", "a".repeat(53))), picked) }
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
        compose.onNodeWithText(sharedWords("camp_dedicate_to")).assertDoesNotExist()
        compose.onNodeWithText(sharedWords("camp_suggest_text", "Kit"), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(sharedWords("camp_no_adding", "Kit")).assertExists()
        compose.onNode(hasText(sharedWords("camp_suggest")) and hasClickAction()).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(CampPick.SUGGEST to null), picked) }
        // Several songs: the caller offers nobody to dedicate them to.
        picks = listOf(CampPick.ADD, CampPick.JUST_ME)
        to = emptyMap()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("camp_dedicate_to")).assertDoesNotExist()
        compose.onNodeWithText(sharedWords("camp_suggest")).assertDoesNotExist()
        // Section 10's words.
        assertEquals("Suggest a song", sharedWords("camp_suggest_song"))
        assertEquals("Suggest", sharedWords("camp_suggest"))
        assertEquals("Sent to Kit. Fingers crossed 🤘", sharedWords("camp_suggest_sent", "Kit"))
        assertEquals("Kit added your song 🤘", sharedWords("camp_suggest_yes", "Kit"))
        assertEquals("Kit says not now", sharedWords("camp_suggest_no", "Kit"))
    }

    @Test
    fun whileADedicatedSongPlaysItsChipSaysWhoItIsForAndFromByTheNamesThisPhoneKnows() {
        // 4.5 (design 3.2, the owner's mockup): "✉ For Auk, from Kit" under the artist, on one line.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.LEVEL)
        val wren = HuddleState(name = "Wren", self = "s-wren", friends = listOf(kit, friend))
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))
        // Paused, so the song stays where it is whatever the clock reads.
        fun playing(by: String?, dedication: CampDedication?) = CampView(CampPhase.LISTENING, campId, "f-kit", "Kit", state.copy(playing = false, by = by, dedication = dedication, members = members))
        var view by mutableStateOf(playing("s-kit", CampDedication("s-auk", "this solo is yours 🎸")))
        compose.setContent { Shell(1f) { Box(Modifier.width(360.dp)) { CampDedicationChip(view, wren) } } }
        val forAuk = sharedWords("camp_dedicated", "Auk", "Kit")
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(forAuk).assertExists().fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        assertFalse("\"$forAuk\" is cut", results.single().isLineEllipsized(0))
        view = playing("s-kit", CampDedication("s-wren"))
        compose.onNodeWithText(sharedWords("camp_dedicates_you", "Kit")).assertExists()
        view = playing("s-wren", CampDedication("s-auk"))
        compose.onNodeWithText(sharedWords("camp_dedicated", "Auk", activity.getString(R.string.camp_you))).assertExists()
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
        val wrens = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend)) to CampView(CampPhase.HOSTING, campId, null, "Wren", playing, ownQueue = true)
        val auks = HuddleState(name = "Auk", self = "s-auk", friends = listOf(wrenFriend)) to CampView(CampPhase.LISTENING, campId, "f-wren", "Wren", playing)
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
        // Not Linnet's friend: by the name they gave, or its stand-in.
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
        var view by mutableStateOf(CampView(CampPhase.HOSTING, campId, null, "Wren", state.copy(playing = false, by = "s-auk", members = members), ownQueue = true))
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
        val view = CampView(CampPhase.HOSTING, campId, null, "Wren", state.copy(playing = false, by = "s-auk"), ownQueue = true)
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
            // The face moves to its new side on the next frame: a tap before it would have the face leave the finger.
            compose.mainClock.advanceTimeByFrame()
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
        var view by mutableStateOf(CampView(CampPhase.HOSTING, campId, null, "Wren", state.copy(playing = false, by = "s-auk", dedication = CampDedication("s-wren")), ownQueue = true))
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
        compose.onNodeWithText(sharedWords("camp_dedicates_you", "Auk")).assertExists()
        // The face stays, with nothing to show on a tap.
        compose.onNodeWithContentDescription(activity.getString(R.string.camp_added_by, "Auk")).assertHasNoClickAction()
        assertEquals(0, compose.onAllNodesWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithText(activity.getString(R.string.camp_added_by, "Auk"), substring = true, useUnmergedTree = true).assertDoesNotExist()
        // Opus r2 P3-2: Kit, a friend, dedicated it and left the Camp, so no chip names them; the bubble and the tap do.
        view = view.copy(state = view.state!!.copy(by = "s-kit"))
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(sharedWords("camp_dedicates_you", "Kit")).assertDoesNotExist()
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

    /**
     * Opus r1 P2-1 and the owner's 1B: in the real player of a Camp hosted here, a song Auk added shows Auk's face and its
     * bubble, and the cover (or the lyrics) is as tall and where it is with no adder; the Camp row stays on screen. At font
     * 1 and 1.5.
     */
    private fun addedTakesNoHeight() {
        val activity = compose.activity
        inTheAppsCamp(listOf(friend)) {
            player()
            for (scale in listOf(1f, 1.5f)) {
                fontScale = scale
                val covers = listOf(null, "s-auk").map { by ->
                    camp(hosting.copy(state = state.copy(playing = false, by = by)))
                    if (by != null) shows(hasContentDescription(activity.getString(R.string.camp_added_by, "Auk")))
                    assertEquals(if (by == null) 0 else 1, compose.onAllNodes(hasContentDescription(activity.getString(R.string.camp_added_by, "Auk"))).fetchSemanticsNodes().size)
                    compose.onNodeWithContentDescription(sharedWords("player_cover", TITLE)).getBoundsInRoot()
                }
                val at = "at font $scale: with no adder ${covers[0]}, with Auk ${covers[1]}"
                assertEquals(at, covers[0].top.value, covers[1].top.value, 0.5f)
                assertEquals(at, (covers[0].bottom - covers[0].top).value, (covers[1].bottom - covers[1].top).value, 0.5f)
                val queue = compose.onAllNodesWithContentDescription(sharedWords("player_queue")).fetchSemanticsNodes().single().boundsInRoot
                val foot = compose.onRoot().getBoundsInRoot().bottom
                assertTrue("at font $scale, the Camp row's Queue at $queue, the screen's foot at $foot", queue.bottom > queue.top && with(compose.density) { queue.bottom.toDp() } <= foot)
            }
        }
    }

    /** Auk's photo and yours, each one colour, so a face shows whose it is ([FriendFace]'s id). */
    private val photos = mapOf("f-auk" to AUK_PHOTO, HuddlePhotos.OWN to OWN_PHOTO).mapValues { (_, color) ->
        NowCover(ByteArrayOutputStream().also { Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray())
    }

    /** Each pixel of the node tagged [tag] near [color], by its x. */
    private fun shown(tag: String, color: Int): List<Int> = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().asAndroidBitmap().let { shot ->
        (0 until shot.width).flatMap { x -> (0 until shot.height).filter { y -> listOf(16, 8, 0).all { abs((color shr it and 0xFF) - (shot.getPixel(x, y) shr it and 0xFF)) <= 12 } }.map { x } }
    }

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
        val forAuk = sharedWords("camp_queue_for", "Auk")
        compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by, "Wren") + " · " + forAuk, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by, "Kit") + " · " + sharedWords("camp_queue_for", sharedWords("camp_you_in_list")), useUnmergedTree = true).assertExists()
        compose.onNodeWithText("· $forAuk", useUnmergedTree = true).assertExists()
        assertEquals("For Auk", forAuk)
    }

    @Test
    fun aMembersLeaveSheetSaysGoodbyeWithOneLineOrJustLeaves() {
        // 4.5 (design 3.7): Leave the Camp, Say goodbye with Rock on picked at first, then Leave.
        val activity = compose.activity
        val left = mutableListOf<String?>()
        compose.setContent { Shell(1f) { LeaveCampSheet(onLeave = { left += it }, onDismiss = {}) } }
        fun chip(words: String) = compose.onNode(hasText(words) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo()
        compose.onNodeWithText(sharedWords("camp_leave_camp")).assertExists()
        compose.onNodeWithText(sharedWords("camp_say_goodbye")).assertExists()
        chip(sharedWords("camp_bye_rock")).assertIsSelected()
        for (words in listOf("camp_bye_cheers", "camp_bye_peace", "camp_bye_night").map { sharedWords(it) } + sharedWords("camp_bye_none")) chip(words).assertIsNotSelected()
        val leave = compose.onNode(hasText(activity.getString(R.string.camp_leave)) and hasClickAction())
        leave.performScrollTo().performClick()
        chip(sharedWords("camp_bye_cheers")).performClick()
        leave.performScrollTo().performClick()
        chip(sharedWords("camp_bye_none")).performClick()
        leave.performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("rock", "cheers", null), left) }
    }

    @Test
    fun aBannerWithTwoActionsHasEachItsOwnButtonOf48DpAndNoTapOnTheBarItself() {
        // 4.5 (design 5.3): CampBar's optional second action, the host's Keep and Skip (and Not now and Add), at 360 dp and
        // twice the font.
        val activity = compose.activity
        val wants = sharedWords("camp_skip_wants", 2, 3)
        val asked = sharedWords("camp_skip_asked", ListFormatter.getInstance().format(listOf("Wren", "Auk")))
        val keep = sharedWords("camp_keep")
        val skip = sharedWords("camp_skip")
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
        val drink = sharedWords("camp_drink")
        val back = sharedWords("camp_drink_back")
        val you = activity.getString(R.string.camp_you)
        compose.onNode(hasText("Auk") and hasText(drink)).assertExists()
        compose.onNode(hasText("Moss") and hasText(sharedWords("camp_lost"))).assertExists()
        compose.onNode(hasText("Kit") and hasText("${activity.getString(R.string.camp_host)} · ${sharedWords("camp_listening")}")).assertExists()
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
    fun theTitleHasTheWholeWidthAndArtistAndAlbumAreOneLineCutAtItsEndWithReduceMotion() {
        val song = song("Music/Made up/long.mp3", title = "A Made-up Song Whose Title Runs On and On Past Two Lines Easily Here", artist = "The Made-up Orchestra of Very Long Names", album = "An Album")
        val book = QueueBook().play(listOf(song.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        val ui = playerUi(book, Repeat.OFF, place = null, Transport(), library = Library.of(listOf(song), Settings()), now = 0)!!
        // With Reduce motion, as before the marquee; scrolling, the marquee tests below.
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalReducedMotion provides true) { Column(Modifier.width(312.dp).testTag(BAND)) { TitleAndLinks(ui, LibrarySettings(), book = null, onChapters = {}) } } } }
        val activity = compose.activity
        // fx5 (item 8): no Share or Send beside the title.
        compose.onNodeWithContentDescription(sharedWords("share")).assertDoesNotExist()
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
                    val ui = remember(marqueeSong) { marqueeUi() }
                    Column(Modifier.requiredWidth(marqueeWidth).testTag(BAND)) { TitleAndLinks(ui, LibrarySettings(), book = null, react = if (marqueeCamp) ({}) else null, onChapters = {}) }
                }
            }
        }
        settle()
    }

    private fun marqueeUi(): PlayerUi {
        marqueeBook = marqueeBook.play(listOf(marqueeSong.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        return playerUi(marqueeBook, Repeat.OFF, place = null, Transport(), library = Library.of(listOf(marqueeSong), Settings()), now = 0)!!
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
        mutableListOf<TextLayoutResult>().also { compose.onNode(hasText(words) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()

    /** How far, in px, [after]'s words sit right of [before]'s: the shift that best lines up their columns' ink. */
    private fun drift(before: Bitmap, after: Bitmap): Int {
        val a = before.ink()
        val b = after.ink()
        return (-DRIFT_REACH..DRIFT_REACH).minBy { shift -> (DRIFT_REACH until a.size - DRIFT_REACH).sumOf { x -> abs(a[x] - b[x + shift]).toLong() } }
    }

    /** Each column's light. */
    private fun Bitmap.ink() = IntArray(width) { x -> (0 until height).sumOf { y -> getPixel(x, y).let { (it shr 16 and 0xFF) + (it shr 8 and 0xFF) + (it and 0xFF) } } }

    /** Where in [frame], in px from its left, [word] is whole; null when it isn't: no place within a third of its ink. */
    private fun placeOf(word: Bitmap, frame: Bitmap): Int? {
        val a = word.ink()
        val b = frame.ink()
        val ground = Bitmap.createBitmap(frame, 0, 0, 1, 1).ink().single() * frame.height
        fun off(at: Int) = a.indices.sumOf { x -> abs(a[x] - b[x + at]).toLong() }
        return (0..b.size - a.size).minBy(::off).takeIf { off(it) * 3 < a.sumOf { ink -> abs(ink - ground).toLong() } }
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
        titleLines()
        // Short enough past the width to loop within a few dozen seconds; an Arabic song's words go the other way.
        for ((way, played) in listOf(
            -1 to song("Music/Made up/short.mp3", title = "A Made-up Song Whose Title Runs Past", artist = MARQUEE_ARTIST, album = "An Album"),
            1 to song("Music/Made up/arabic.mp3", title = ARABIC_TITLE, artist = ARABIC_ARTIST, album = "ألبوم البحر"),
        )) {
            marqueeSong = played
            settle()
            val starts = frames()
            compose.mainClock.advanceTimeBy(2_000)
            val before = frames()
            compose.mainClock.advanceTimeBy(600)
            val after = frames()
            for (i in 0..1) {
                val which = "${if (way > 0) "Arabic" else "English"} ${if (i == 0) "title" else "line"}"
                assertEquals("the $which moves 30 dp/s, 0.6 s of it", way * 30 * 0.6f * compose.density.density, drift(before[i], after[i]).toFloat(), 3f)
                // Back at its start at the loop's end (sampled each 64 ms), then 2 s before it moves again (each 50 ms).
                fun frame() = if (i == 0) titleFrame() else lineFrame()
                val word = Bitmap.createBitmap(starts[i], if (way > 0) starts[i].width - WORD else 0, 0, WORD, starts[i].height)
                // Out of a wait it may be in (the title's search ran the line's clock too) first. The clock moves in whole
                // frames, so the times are its own.
                val waiting = compose.mainClock.currentTime
                while (starts[i].sameAs(frame())) {
                    assertTrue("the $which moves off within 60 s", compose.mainClock.currentTime - waiting < 60_000)
                    compose.mainClock.advanceTimeBy(250)
                }
                val from = compose.mainClock.currentTime
                var seen = from
                var last = frame()
                var at = placeOf(word, last)
                while (!starts[i].sameAs(last)) {
                    assertTrue("the $which loops within 60 s", compose.mainClock.currentTime - from < 60_000)
                    seen = compose.mainClock.currentTime
                    // Four frames, 5.76 px: no jump, where the loop's end becomes its start either.
                    compose.mainClock.advanceTimeBy(64)
                    last = frame()
                    val now = placeOf(word, last)
                    if (at != null && now != null) assertTrue("the $which's first word runs on without a jump, from $at to $now px at $seen", way * (now - at) in 0..8)
                    if (starts[i].sameAs(last)) assertTrue("the $which's first word is in sight before it starts again", at != null)
                    at = now
                }
                val back = compose.mainClock.currentTime
                while (starts[i].sameAs(frame())) {
                    assertTrue("the $which moves on within 60 s", compose.mainClock.currentTime - back < 60_000)
                    compose.mainClock.advanceTimeBy(50)
                }
                val moved = compose.mainClock.currentTime
                assertTrue("the $which waits 2 s at its loop's end: back between $seen and $back, moving by $moved", moved - back <= 2_070 && moved - seen >= 2_000)
            }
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
        assertEquals("the title's box starts with its room", band().left, title.left, 1f)
        assertEquals("the title's box ends with its room", band().right, title.right, 1f)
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
            // The 4 dp beside the line's room, at its height.
            val beside = compose.onNodeWithTag(BAND).captureToImage().asAndroidBitmap()
            val rows = (line().top - band().top).toInt() until (line().bottom - band().top).toInt()
            assertTrue("$at: no words beside the line's room", (0 until (4 * compose.density.density).toInt()).all { x -> rows.all { y -> beside.getPixel(x, y) == beside.getPixel(0, 0) } })
        }
        // Each name still opens its page from TalkBack: by its link in the words, and by its action.
        val node = compose.onNodeWithText(meta()).fetchSemanticsNode()
        assertEquals(listOf("artist", "album"), node.config[SemanticsProperties.Text].single().getLinkAnnotations(0, meta().length).map { (it.item as LinkAnnotation.Clickable).tag })
        val actions = node.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }
        assertEquals("an action for each name", listOf(sharedWords("player_menu_artist"), sharedWords("player_menu_album")), actions.map { it.label })
        for ((action, page) in actions.zip(listOf(Page.Artist(MARQUEE_ARTIST), Page.Album(albumKey(marqueeSong)!!)))) {
            compose.runOnIdle { action.action() }
            compose.runOnIdle { assertEquals(action.label, page, marqueeNav.state.pages.last()) }
        }
    }

    @Test
    fun aSelfTitledAlbumsLineHasAnActionForTheArtistAndAnotherForTheAlbum() {
        marqueeSong = song("Music/Made up/Low Tide.mp3", title = "Low Tide", artist = "Harbour Glass", album = "Harbour Glass")
        titleLines()
        val actions = compose.onNodeWithText(meta()).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        for ((which, page) in listOf(Page.Artist("Harbour Glass"), Page.Album(albumKey(marqueeSong)!!)).withIndex()) {
            // As Android runs one: the first that has the label chosen.
            val label = actions[which].label
            compose.runOnIdle { actions.first { it.label == label }.action() }
            compose.runOnIdle { assertEquals("\"$label\", action $which", page, marqueeNav.state.pages.last()) }
        }
        assertEquals("no two sound the same", 2, actions.distinctBy { it.label }.size)
    }

    @Test
    fun aShortLineOfTwoScriptsReadsFromItsFirstWordsSideOnEitherPhoneWithReduceMotionToo() {
        titleLines()
        for (rtlPhone in listOf(false, true)) {
            for (arabicFirst in listOf(true, false)) {
                for (reduced in listOf(false, true)) {
                    marqueeDirection = if (rtlPhone) LayoutDirection.Rtl else LayoutDirection.Ltr
                    reducedMotion = reduced
                    marqueeSong = song("Music/Made up/two.mp3", title = "Low Tide", artist = if (arabicFirst) "فرقة الميناء" else "Harbour Glass", album = if (arabicFirst) "Harbour Glass" else "ألبوم البحر")
                    settle()
                    val drawn = layoutOf(meta())
                    val artist = drawn.getBoundingBox(1).center.x
                    val album = drawn.getBoundingBox(meta().length - 2).center.x
                    assertTrue("${meta()} on an ${if (rtlPhone) "Arabic" else "English"} phone, Reduce motion $reduced: the artist at $artist, the album at $album", if (arabicFirst) artist > album else artist < album)
                }
            }
        }
    }

    @Test
    fun aRoomThatChangesInMidScrollStartsBothLinesOverAndOneWideEnoughRestsThemCentredOnce() {
        marqueeSong = song("Music/Made up/room.mp3", title = "A Made-up Song Whose Title", artist = "The Made-up Orchestra of Names", album = "Album")
        marqueeWidth = 220.dp
        titleLines()
        val narrow = frames()
        marqueeWidth = 250.dp
        settle()
        compose.mainClock.advanceTimeBy(4_000)
        marqueeWidth = 220.dp
        settle()
        assertEquals("narrower, both are at their start", listOf(true, true), narrow.sameAs(frames()))
        compose.mainClock.advanceTimeBy(1_200)
        assertEquals("and wait 1.5 s", listOf(true, true), narrow.sameAs(frames()))
        compose.mainClock.advanceTimeBy(2_800)
        assertEquals("then scroll", listOf(false, false), narrow.sameAs(frames()))
        marqueeWidth = 350.dp
        settle()
        val wide = frames()
        compose.mainClock.advanceTimeBy(6_000)
        assertEquals("wide enough, both rest", listOf(true, true), wide.sameAs(frames()))
        // The one copy, or layoutOf finds two.
        assertEquals("the line is as wide as its words", layoutOf(meta()).size.width.toFloat(), line().width, 1f)
        assertEquals("the line is centred", band().center.x, line().center.x, 1f)
    }

    @Test
    fun aKeyboardStopsOnceAtEachNameOfAScrollingLine() {
        lateinit var focus: FocusManager
        lateinit var input: InputModeManager
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell(1f) {
                focus = LocalFocusManager.current
                input = LocalInputModeManager.current
                Column(Modifier.width(312.dp)) { TitleAndLinks(remember { marqueeUi() }, LibrarySettings(), book = null, onChapters = {}) }
            }
        }
        settle()
        assertTrue("on a keyboard", compose.runOnIdle { input.requestInputMode(InputMode.Keyboard) })
        val stops = List(6) {
            compose.runOnIdle { focus.moveFocus(FocusDirection.Next) }
            settle()
            compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().map { it.positionInRoot.x + it.size.width / 2f }
        }.flatten().distinct().sorted()
        // The first copy starts where the line's room does.
        val laid = mutableListOf<TextLayoutResult>().also { compose.onAllNodes(hasText(meta()) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)[0].fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
        val names = listOf(0 to MARQUEE_ARTIST.length, MARQUEE_ARTIST.length + 3 to meta().length).map { (from, to) -> line().left + (laid.getBoundingBox(from).left + laid.getBoundingBox(to - 1).right) / 2 }
        assertEquals("the names a keyboard stops at, $stops", 2, stops.size)
        assertTrue("it stops at the artist and the album of the first copy, $names: $stops", names.zip(stops).all { (name, stop) -> abs(name - stop) < 5 })
    }

    @Test
    fun theArtistAndTheAlbumOpenWhereTheyAreDrawnWhileTheLineScrolls() {
        // basicMarquee moves only the drawing: a tap would land on the words that were there before. Where each name
        // sits in the words, read off the line with Reduce motion in a band wide enough to keep them whole.
        reducedMotion = true
        marqueeWidth = 1_000.dp
        titleLines()
        val whole = layoutOf(meta())
        val names = listOf("Names" to Page.Artist(MARQUEE_ARTIST), "An Album" to Page.Album(albumKey(marqueeSong)!!)).map { (words, page) ->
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
        // On to where the line comes again, its first word in the middle of the room.
        val room = line().width
        val far = whole.getLineRight(0) - whole.getLineLeft(0) + room / 3 - room / 2
        compose.mainClock.advanceTimeBy(((far - moved) / (30 * compose.density.density) * 1_000).toLong())
        compose.onRoot().performTouchInput { click(Offset(start + room / 2 + 10 * compose.density.density, line().center.y)) }
        compose.runOnIdle { assertEquals("the artist as the line comes again", Page.Artist(MARQUEE_ARTIST), marqueeNav.state.pages.last()) }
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
            assertTrue("Reduce motion $reduced: its box is no wider than its room", compose.onNodeWithText(words).fetchSemanticsNode().boundsInRoot.width <= 312 * compose.density.density + 1)
            compose.mainClock.advanceTimeBy(1_200)
            assertTrue("Reduce motion $reduced: still at 1.2 s", still.sameAs(frame()))
            compose.mainClock.advanceTimeBy(1_000)
            assertEquals("Reduce motion $reduced: still at 2.2 s", reduced, still.sameAs(frame()))
        }
        assertTrue(layoutOf(words).isLineEllipsized(0))
    }

    @Test
    fun wordsReadTheWayOfTheirFirstStrongLetterElseThePhones() {
        var phone by mutableStateOf(LayoutDirection.Ltr)
        var words by mutableStateOf("")
        lateinit var read: LayoutDirection
        compose.setContent { CompositionLocalProvider(LocalLayoutDirection provides phone) { read = wordsDirection(words) } }
        for ((given, on, reads) in listOf(
            Triple(ARABIC_TITLE, LayoutDirection.Ltr, LayoutDirection.Rtl),
            Triple("1999 $ARABIC_TITLE", LayoutDirection.Ltr, LayoutDirection.Rtl),
            Triple(MARQUEE_TITLE, LayoutDirection.Rtl, LayoutDirection.Ltr),
            Triple("Paper أغنية", LayoutDirection.Rtl, LayoutDirection.Ltr),
            Triple("1999", LayoutDirection.Ltr, LayoutDirection.Ltr),
            Triple("1999", LayoutDirection.Rtl, LayoutDirection.Rtl),
            Triple("", LayoutDirection.Ltr, LayoutDirection.Ltr),
            Triple("", LayoutDirection.Rtl, LayoutDirection.Rtl),
        )) {
            phone = on
            words = given
            compose.waitForIdle()
            assertEquals("\"$given\" on a phone that reads $on", reads, read)
        }
    }

    @Test
    fun bothLinesHoldStillUnderTheQueueAndUnderAViewOverThePlayerAndStartOverAfter() {
        // The council (marquee r1, B1): the queue's panel and the views over the player (Full lyrics, the equalizer)
        // leave it drawn, and its title went on scrolling there. The bar's on-top test says when it is covered.
        val activity = compose.activity
        val nav = Navigator(NavState.start(DockTab.LIBRARY).show(FullScreen.Player))
        compose.mainClock.autoAdvance = false
        player(listOf(marqueeSong.ref), nav, ::withMarqueeSong)
        settle()
        val start = frames()
        compose.mainClock.advanceTimeBy(2_500)
        assertEquals("on top, both scroll", listOf(false, false), start.sameAs(frames()))
        compose.runOnUiThread { nav.show(FullScreen.Equalizer) }
        settle()
        assertEquals("under the equalizer, both are at their start", listOf(true, true), start.sameAs(frames()))
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals("under the equalizer, both hold still", listOf(true, true), start.sameAs(frames()))
        compose.runOnUiThread { nav.close(FullScreen.Equalizer) }
        settle()
        assertEquals("back on top, both start over", listOf(true, true), start.sameAs(frames()))
        compose.mainClock.advanceTimeBy(1_200)
        assertEquals("and wait 1.5 s", listOf(true, true), start.sameAs(frames()))
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("then scroll", listOf(false, false), start.sameAs(frames()))
        // The queue's panel takes both from TalkBack and the eye, so where they are once the panel is down says whether
        // they went on: mid-words if they did.
        compose.onNodeWithContentDescription(sharedWords("player_queue")).performClick()
        compose.mainClock.advanceTimeBy(5_000)
        compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("after the queue, both start over", listOf(true, true), start.sameAs(frames()))
    }

    @Test
    fun bothLinesRestAtTheirStartUnderACampsQueue() {
        compose.mainClock.autoAdvance = false
        camp(hosting)
        player(listOf(marqueeSong.ref), Navigator(NavState.start(DockTab.LIBRARY).show(FullScreen.Player)), ::withMarqueeSong)
        settle()
        val start = frames()
        compose.mainClock.advanceTimeBy(2_500)
        assertEquals("on top, both scroll", listOf(false, false), start.sameAs(frames()))
        compose.onNodeWithContentDescription(sharedWords("player_queue")).performClick()
        settle()
        assertEquals("under the Camp's queue, both are at their start", listOf(true, true), start.sameAs(frames()))
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals("under the Camp's queue, both hold still", listOf(true, true), start.sameAs(frames()))
        compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(1_000)
        assertFalse("the Camp's queue is closed", ShadowDialog.getLatestDialog().isShowing)
        assertEquals("after the Camp's queue, both are at their start", listOf(true, true), start.sameAs(frames()))
        compose.mainClock.advanceTimeBy(3_000)
        assertEquals("then both scroll again", listOf(false, false), start.sameAs(frames()))
    }

    /** [app] with [marqueeSong] playing, its tags as the library has them. */
    private fun withMarqueeSong(app: UiGraph): UiGraph = object : UiGraph by app {
        override val player = object : PlayerUiPort by app.player { override val ui = MutableStateFlow<PlayerUi?>(marqueeUi()) }
    }

    private fun frames() = listOf(titleFrame(), lineFrame())

    /** Whether the title, then the line, are drawn as in [other]. */
    private fun List<Bitmap>.sameAs(other: List<Bitmap>) = zip(other) { a, b -> a.sameAs(b) }

    @Test
    fun theLibrarysCampCardIsOneRowOf64To72DpWithItsLabelSongAndButtonOnOneLineEach() {
        var taps = 0
        var scale by mutableStateOf(1f)
        val label = sharedWords("camp_on_count", 2)
        compose.setContent {
            Shell(scale) {
                key(scale) {
                    Box(Modifier.width(360.dp)) {
                        CampCardRow(label, CardSong("A Made-up Song With a Rather Long Title", "The Made-up Band", null, 200_000), sharedWords("camp_open"), Modifier.testTag(CAMP)) { taps++ }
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
        compose.onNodeWithText(sharedWords("camp_open")).performClick()
        compose.runOnIdle { assertEquals(2, taps) }
        scale = 1.5f
        compose.waitForIdle()
        val large = compose.onNodeWithTag(CAMP).getBoundsInRoot()
        assertTrue("at font 1.5 the card is ${large.bottom - large.top}", large.bottom - large.top <= 96.dp)
    }

    @Test
    fun theHostsCampCardCountsThemWithTheListeningMembers() {
        // U2f: the count reaches the words as a plain number, through the card the Library and Huddle pages show.
        camp(hosting.copy(state = state.copy(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Kit", CampMemberState.LISTENING, "s-kit")))))
        try {
            compose.setContent { Shell(1f) { CampCardHost(Modifier) } }
            compose.waitUntil(5_000) { compose.onAllNodesWithText(sharedWords("camp_on_count", 3)).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            camp(CampView())
        }
    }

    @Test
    fun aMemberIsAskedOncePerJoinToKeepTheCampsSongsTheirLastAnswerFirstWholeAtFont15() {
        // fx14: in place of fx5's one-time note. The last answer is the filled button, at the end (ConfirmDialog's order).
        runBlocking { Lyrify.settings(compose.activity).update { it.copy(camp = it.camp.copy(keep = false)) } }
        camp(member.copy(phase = CampPhase.JOINING))
        compose.setContent { Shell(1.5f) { CampAnswerSheets(rememberCampView()) } }
        val activity = compose.activity
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_keep_ask"))).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(sharedWords("camp_keep_ask_text", "Kit")).assertExists()
        val keep = compose.onNodeWithText(sharedWords("camp_keep_yes")).getBoundsInRoot()
        val not = compose.onNodeWithText(sharedWords("camp_keep_no")).getBoundsInRoot()
        assertTrue("Don't keep, the last answer, comes last (the filled one)", not.top > keep.top || not.left > keep.left)
        for (words in listOf(sharedWords("camp_keep_yes"), sharedWords("camp_keep_no"))) {
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            assertTrue("$words whole on one line at font 1.5", results.single().lineCount == 1 && !results.single().isLineEllipsized(0))
        }
        compose.onNodeWithText(sharedWords("camp_keep_yes")).performClick()
        compose.waitForIdle()
        compose.waitUntil(10_000) {
            // The answer is stored on the activity's scope, handed back through the main looper (as player() waits).
            shadowOf(Looper.getMainLooper()).idle()
            HuddleGraph.camp(activity).view.value.keep == true && runBlocking { Lyrify.settings(activity).settings.first() }.camp.keep
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_keep_ask"))).fetchSemanticsNodes().isEmpty() }
        // A Camp whose host keeps songs temporary asks nothing.
        camp(member.copy(state = state.copy(membersKeep = false)))
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("camp_keep_ask")).assertDoesNotExist()
    }

    @Test
    fun campSettingsLetAMemberChangeWhetherTheyKeepTheSongsOrSayPlainlyTheHostKeepsThemTemporary() {
        var allowed by mutableStateOf(true)
        var kept: Boolean? = null
        compose.setContent {
            Shell(1f) {
                CampSettingsSheet(false, who = sharedWords("camp_control_host"), rules = CampSettings(membersKeep = allowed), lateMs = 0, keep = true, hostName = "Kit", cleanWords = false, onRules = {}, onKeep = { kept = it }, onLate = {}, onCleanWords = {}, onLeave = {}, onEnd = {}, onDismiss = {})
            }
        }
        val activity = compose.activity
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_keep_songs"))).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(sharedWords("camp_keep_songs")).performClick()
        compose.runOnIdle { assertEquals(false, kept) }
        allowed = false
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("camp_keep_songs")).assertDoesNotExist()
        compose.onNodeWithText(sharedWords("camp_keep_host_off", "Kit")).assertExists()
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
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_invite"))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(sharedWords("camp_invite_count", 2)).assertExists()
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
                    CampSettingsSheet(true, who = sharedWords("camp_control_you"), rules = rules, lateMs = 0, keep = true, hostName = "", cleanWords = false, onRules = { changed = it }, onKeep = {}, onLate = {}, onCleanWords = {}, onLeave = {}, onEnd = {}, onDismiss = {})
                } else {
                    StartCampSheet(listOf(friend), emptyList(), "Paper Lantern", CampSettings(membersKeep = false), null, onDismiss = {}) { _, picked -> started = picked }
                }
            }
        }
        val activity = compose.activity
        val keep = sharedWords("camp_members_keep")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(keep)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(keep).performScrollTo().performClick()
        compose.onNode(hasText(activity.getString(R.string.camp_start)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(true, started?.membersKeep) }
        // Nothing to keep while it sends nothing.
        compose.onNodeWithText(sharedWords("camp_auto_send")).performScrollTo().performClick()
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
                    CampSettingsSheet(true, who = sharedWords("camp_control_all"), rules = CampSettings(control = CampControl.EVERYONE), lateMs = 0, keep = true, hostName = "", cleanWords = false, onRules = {}, onKeep = {}, onLate = {}, onCleanWords = {}, onLeave = {}, onEnd = {}, onDismiss = {})
                } else {
                    StartCampSheet(listOf(friend), emptyList(), "Paper Lantern", CampSettings(), null, onDismiss = {}) { _, picked -> started = picked }
                }
            }
        }
        val activity = compose.activity
        val add = sharedWords("camp_members_add")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(add)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(add).performScrollTo().performClick()
        // Everyone adds songs already: no switch, and Wren's choice waits for Only me.
        compose.onNodeWithText(sharedWords("camp_everyone")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(add).assertDoesNotExist()
        compose.onNode(hasText(activity.getString(R.string.camp_start)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(CampSettings(control = CampControl.EVERYONE, membersAdd = true), started) }
        settings = true
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_auto_send"))).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(add).assertDoesNotExist()
    }

    @Test
    fun theHostPicksWhoCanJoinAndAnOpenCampStartsWithNoOnePicked() {
        val kit = friend.copy(id = "f-kit", name = "Kit", self = "s-kit")
        var started: Pair<Set<String>, CampSettings>? = null
        compose.setContent { Shell(1f) { StartCampSheet(listOf(kit), emptyList(), "Paper Lantern", CampSettings(), null, onDismiss = {}) { ids, rules -> started = ids to rules } } }
        val activity = compose.activity
        val free = sharedWords("camp_join_free")
        val start = hasText(activity.getString(R.string.camp_start)) and hasClickAction()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(free)).fetchSemanticsNodes().isNotEmpty() }
        // Invite only, the host's last choice: Kit is picked; with no one picked nothing starts.
        compose.onNodeWithText(sharedWords("camp_join_invite_text")).assertExists()
        compose.onNodeWithText("Kit").performClick()
        compose.onNode(start).assertIsNotEnabled()
        // Free to join: no one to pick, every friend on KJB 4.2 or newer can join.
        compose.onNodeWithText(free).performClick()
        compose.onNodeWithText(sharedWords("camp_join_free_text")).assertExists()
        compose.onNodeWithText("Kit").assertDoesNotExist()
        compose.onNode(start).performClick()
        compose.runOnIdle { assertEquals(emptySet<String>() to CampSettings(join = CampJoin.FREE), started) }
        compose.onNodeWithText(sharedWords("camp_join_ask")).performScrollTo().performClick()
        compose.onNodeWithText(sharedWords("camp_join_ask_text")).assertExists()
    }

    @Test
    fun aFriendAskingToJoinAsksTheHostToLetThemInOrNotNow() {
        camp(CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw", knocks = listOf(CampKnock("f-kit", "Kit"))))
        compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
        val activity = compose.activity
        val title = sharedWords("camp_asks_join", "Kit")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(sharedWords("camp_let_in")) and hasClickAction()).assertExists()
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
            compose.onNodeWithText(sharedWords("camp_just_me")).performClick()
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
        val let = sharedWords("camp_let_control")
        val back = sharedWords("camp_take_control")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(let)).fetchSemanticsNodes().isNotEmpty() }
        // Kit controls (every phone says so); Moss can be let; Rook's KJB (4.2) cannot, so no button.
        compose.onNodeWithText("${sharedWords("camp_listening")} · ${sharedWords("camp_member_controls")}", useUnmergedTree = true).assertExists()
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
        val invite = hasText(sharedWords("camp_invite_friend")) and hasClickAction()
        compose.waitUntil(10_000) { compose.onAllNodes(invite).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(invite).performClick()
        compose.runOnIdle { assertEquals(CampSheet.Invite, sheet) }
        // A member's Who's in the Camp, even one who controls, has no invite.
        camp(member.copy(state = state.copy(control = CampControl.EVERYONE)))
        sheet = CampSheet.Members
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_members"))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(sharedWords("camp_invite_friend")).assertDoesNotExist()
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
            val invite = hasText(sharedWords("camp_invite_friend")) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(invite).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(invite).performClick()
            compose.runOnIdle { assertEquals(CampSheet.Invite, sheet) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_ask_invite_title", "Kit"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(sharedWords("camp_ask_invite_text", "Kit")).assertExists()
            // Auk is in the Camp and Rook's KJB cannot join: Moss alone.
            compose.onNodeWithText("Auk").assertDoesNotExist()
            compose.onNodeWithText("Rook").assertDoesNotExist()
            compose.onNodeWithText("Moss").performClick()
            compose.onNode(hasText(sharedWords("camp_ask_invite_button")) and hasClickAction()).performClick()
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                sentTo(kit).any { it is Message.CampSignal && it.type == CampSignalType.BRING && it.who == moss.self }
            }
            // Asked shows once the host acks it, never on the send alone.
            compose.runOnIdle { assertNotEquals(sharedWords("camp_bring_asked", "Kit"), toasts.current?.toast?.text) }
            for (view in listOf(member.copy(campId = CAMP_ID, state = now.copy(join = CampJoin.ASK)), member.copy(campId = CAMP_ID, state = now, hostId = "f-moss", hostName = "Moss"))) {
                camp(view)
                sheet = CampSheet.Members
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_members"))).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(sharedWords("camp_invite_friend")).assertDoesNotExist()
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
                        title = sharedWords("camp_ask_invite_title", "Kit"),
                        text = sharedWords("camp_ask_invite_text", "Kit"),
                        everyone = sharedWords("camp_ask_invite_everyone"),
                        full = sharedWords("camp_ask_invite_full"),
                        group = sharedWords("camp_ask_invite_group"),
                        button = sharedWords("camp_ask_invite_button"),
                        onDismiss = {},
                    ) { asked = it }
                }
            }
        }
        val title = sharedWords("camp_ask_invite_title", "Kit")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        val width = 320.dp
        for (rtl in listOf(false, true)) {
            direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            compose.waitForIdle()
            for (words in listOf(title, sharedWords("camp_ask_invite_text", "Kit"), sharedWords("camp_ask_invite_group"), sharedWords("camp_ask_invite_button"), juniper.name)) {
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
        compose.onNode(hasText(sharedWords("camp_ask_invite_button")) and hasClickAction()).performClick()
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
            val used = sharedWords("camp_ask_invite_used", Messages.CAMP_BRINGS_MAX)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(used)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(sharedWords("camp_ask_invite_full")).assertDoesNotExist()
            val nine = listOf("Auk", "Rook", "Juniper", "Bramble", "Fennel", "Quill", "Sable", "Thistle", "Moss").map { CampMember(it, CampMemberState.LISTENING, "s-${it.lowercase()}") }
            camp(asked.copy(state = now.copy(members = nine)))
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_ask_invite_full"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(used).assertDoesNotExist()
        }
    }

    @Test
    fun anInviteOnAMembersAskThatCannotGoSaysTheCampIsFullOnlyWhenItIs() {
        // Council r1 (F1): the host's Invite sent nothing; a full Camp says so, any other Try again.
        val activity = compose.activity
        val title = sharedWords("camp_wants_invite", "Kit", "Moss")
        val nine = listOf("Auk", "Rook", "Juniper", "Bramble", "Fennel", "Quill", "Sable", "Thistle", "Linnet").map { CampMember(it, CampMemberState.LISTENING, "s-${it.lowercase()}") }
        compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
        for ((members, words) in listOf(nine to "camp_invite_full", state.members to "camp_not_invited")) {
            camp(CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw", state = state.copy(members = members), brings = listOf(CampBring("f-kit", "Kit", "f-moss", "Moss"))))
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(sharedWords("camp_invite")) and hasClickAction()).performClick()
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == sharedWords(words)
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
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_asks_join", "Auk"))).fetchSemanticsNodes().isNotEmpty() }
        camp(CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw", brings = listOf(bring)))
        val title = sharedWords("camp_wants_invite", "Kit", "Moss")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(sharedWords("camp_asks_join_text")).assertExists()
        compose.onNode(hasText(sharedWords("camp_invite")) and hasClickAction()).assertExists()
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
        val add = sharedWords("camp_add_friend")
        val listening = sharedWords("camp_listening")
        val width = 320.dp
        for (rtl in listOf(false, true)) {
            direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            compose.waitForIdle()
            compose.onNode(hasText(add) and hasClickAction()).assertExists()
            val button = compose.onNode(hasText(add) and hasClickAction()).getBoundsInRoot()
            val name = compose.onNodeWithText("Auk", useUnmergedTree = true).getBoundsInRoot()
            val drink = compose.onNode(hasText(sharedWords("camp_drink")) and hasClickAction()).getBoundsInRoot()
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
        compose.onNodeWithText(sharedWords("camp_requested")).assertIsNotEnabled().performClick()
        meet = MeetState.ACCEPT
        compose.waitForIdle()
        compose.onNode(hasText(sharedWords("camp_request_accept")) and hasClickAction()).performClick()
        meet = null
        compose.waitForIdle()
        for (words in listOf(add, sharedWords("camp_requested"), sharedWords("camp_request_accept"))) compose.onNodeWithText(words).assertDoesNotExist()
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
            val add = hasText(sharedWords("camp_add_friend")) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(add).fetchSemanticsNodes().isNotEmpty() }
            camp(member.copy(state = members, meets = listOf(CampMeet("s-auk", "Auk", "code-1", declined = true))))
            compose.onNode(hasText(sharedWords("camp_request_accept")) and hasClickAction()).performClick()
            compose.runOnIdle { assertEquals(CampSheet.Request("s-auk", "Auk"), sheet) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_wants_friends", "Auk"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(sharedWords("camp_request_accept")) and hasClickAction()).assertExists()
            compose.onNode(hasText(sharedWords("camp_decline")) and hasClickAction()).assertExists()
            compose.onNode(hasText(sharedWords("camp_stop_requests", "Auk")) and hasClickAction()).assertExists()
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
            val add = hasText(sharedWords("camp_add_friend")) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(add).fetchSemanticsNodes().isNotEmpty() }
            creating = CompletableDeferred()
            compose.onNode(add).performClick()
            val requested = sharedWords("camp_requested")
            // From the tap, while the request is still being made: a second tap finds nothing to press (council r2).
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(requested)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(requested).assertIsNotEnabled()
            compose.onNode(add).assertDoesNotExist()
            creating.complete(Unit)
            compose.waitUntil(10_000) { runBlocking { withTimeout(10.seconds) { HuddleGraph.huddle(activity).state.first() } }.invites.isNotEmpty() && HuddleGraph.camp(activity).view.value.adding.isEmpty() }
            // The row reads it from Huddle's state now, no longer from the tap.
            compose.waitForIdle()
            shows(hasText(requested))
            compose.onNodeWithText(requested).assertIsNotEnabled()
            assertEquals(listOf("s-auk" to campId), runBlocking { withTimeout(10.seconds) { HuddleGraph.huddle(activity).state.first() } }.invites.map { it.forSelf to it.campId })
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
        val title = sharedWords("camp_wants_friends", name)
        val stop = sharedWords("camp_stop_requests", name)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(sharedWords("camp_wants_friends_text")).assertExists()
        compose.onNode(hasText(sharedWords("camp_decline")) and hasClickAction()).assertExists()
        compose.onNode(hasText(sharedWords("camp_request_accept")) and hasClickAction()).assertExists()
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
        val also = sharedWords("camp_also_asked", name)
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
        val title = sharedWords("camp_wants_friends", "Auk")
        val answers = listOf("camp_decline", "camp_request_accept").map { sharedWords(it) } + sharedWords("camp_stop_requests", "Auk")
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
            compose.onNodeWithText(sharedWords("camp_request_accept")).assertDoesNotExist()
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
                CampSaid.RequestSent("Auk") to sharedWords("camp_request_sent", "Auk"),
                CampSaid.RequestTaken to sharedWords("camp_request_taken"),
                CampSaid.RequestLeft("Auk") to activity.getString(R.string.camp_request_left, "Auk"),
                CampSaid.RequestEnded to activity.getString(R.string.camp_request_ended),
                CampSaid.Friends("Auk") to activity.getString(R.string.huddle_joined, "Auk"),
                CampSaid.NoAnswer to activity.getString(R.string.huddle_no_answer),
                CampSaid.RequestsFull to sharedWords("camp_requests_full", Camp.REQUESTS_MAX),
            )) {
                assertTrue(saying.tryEmit(said))
                compose.waitUntil(5_000) { toasts.current?.toast?.text == words }
            }
            // Stop requests from Auk on their request's sheet: on this phone's stop list, the request gone, and Undo.
            camp(member.copy(state = state.copy(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk", meets = true))), keep = true, meets = listOf(CampMeet("s-auk", "Auk", "code-1"))))
            val stop = hasText(sharedWords("camp_stop_requests", "Auk")) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(stop).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(stop).performClick()
            compose.waitUntil(5_000) {
                // The stop list's write runs its change on the sheet's scope, the main thread.
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == sharedWords("camp_requests_stopped", "Auk")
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
        val row = sharedWords("camp_members_invite")
        var started: CampSettings? = null
        var start by mutableStateOf(true)
        var rules by mutableStateOf(CampSettings())
        compose.setContent {
            Shell(1f) {
                if (start) {
                    StartCampSheet(listOf(kit), emptyList(), "Paper Lantern", CampSettings(), null, onDismiss = {}) { _, picked -> started = picked }
                } else {
                    CampSettingsSheet(true, who = sharedWords("camp_control_you"), rules = rules, lateMs = 0, keep = true, hostName = "", cleanWords = false, onRules = { rules = it }, onKeep = {}, onLate = {}, onCleanWords = {}, onLeave = {}, onEnd = {}, onDismiss = {})
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(row)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(sharedWords("camp_members_invite_text")).assertExists()
        val above = { compose.onNodeWithText(row).fetchSemanticsNode().boundsInRoot.top < compose.onNodeWithText(sharedWords("camp_who_controls")).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(above())
        compose.onNodeWithText(row).performScrollTo().performClick()
        compose.onNode(hasText(activity.getString(R.string.camp_start)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(CampSettings(membersInvite = true), started) }
        compose.onNodeWithText(sharedWords("camp_join_ask")).performScrollTo().performClick()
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
        val send = hasText(sharedWords("camp_invite")) and hasClickAction()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Kit")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(send).assertIsNotEnabled()
        // Juniper has an invite: shown as Invited, nothing to tick.
        compose.onNodeWithText(sharedWords("camp_invited")).assertExists()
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
        val shared = sharedWords("camp_queue_with", ListFormatter.getInstance().format(listOf(member.hostName, "Juniper")))
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(shared)).fetchSemanticsNodes().isNotEmpty() }
        // No one but the host: as before.
        camp(member.copy(state = state.copy(members = listOf(CampMember("Moss", CampMemberState.LISTENING, "s-moss")))))
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_queue_host", member.hostName!!))).fetchSemanticsNodes().isNotEmpty() }
        // Everyone controls: so says the host's queue too (Grok review).
        camp(hosting.copy(state = juniperControls.copy(control = CampControl.EVERYONE)))
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_queue_all"))).fetchSemanticsNodes().isNotEmpty() }
        camp(CampView())
    }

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
        compose.onNodeWithText(sharedWords("camp_save")).performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(ask)).fetchSemanticsNodes().isEmpty() }
        // It goes on downloading as a kept Camp song: the heart waits meanwhile, as for any (fx5).
        compose.waitUntil(10_000) {
            // Save runs on the activity's scope, handed back through the main looper (as player() waits).
            shadowOf(Looper.getMainLooper()).idle()
            HuddleGraph.files(activity).incoming.value["file-9"]?.temporary == false
        }
        compose.onAllNodes(hasContentDescription(sharedWords("camp_wait_download"))).onFirst().assertExists()
        val file = HuddleGraph.files(activity).incoming.value.getValue("file-9").file
        assertFalse(runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == saved })
        // Saved: the love the tap asked for lands on the saved song, never the temporary address.
        incoming(mapOf("file-9" to IncomingFile("file-9", null, lantern, file, FileStage.SAVED, saved = saved)))
        compose.waitUntil(10_000) { runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == saved } }
        compose.waitUntil(5_000) { toasts.current?.toast?.text == sharedWords("lib_favourites_added") }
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
        compose.onNodeWithText(sharedWords("camp_save")).performClick()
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
        val why = sharedWords("camp_temp_host")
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
                    CampBand(sharedWords("camp_with", "Kit"), CampSync.Temporary, sharedWords("camp_control_host"), "Kit", listOf(CampFace("Kit", "f-kit", you = false, host = true, away = false)), onClose = {}, onSettings = {}, onMembers = {})
                }
            }
        }
        val words = sharedWords("camp_sync_temporary")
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
        fun button(words: String) = compose.onNodeWithContentDescription(words).fetchSemanticsNode().boundsInRoot
        // Every tenth of a second for [ms], no bubble over one of [buttons].
        fun clear(ms: Int, buttons: List<String>) = repeat(ms / 100) {
            compose.mainClock.advanceTimeBy(100)
            val over = bubbles().filter { bubble -> buttons.any { button(it).overlaps(bubble) } }
            assertTrue("bubbles $over over the buttons at ${it * 100} ms", over.isEmpty())
        }
        repeat(12) { react(it) }
        clear(1_000, listOf(sharedWords("camp_react")))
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
        fun bounds(words: String) = compose.onNodeWithContentDescription(words).assertHasClickAction().getBoundsInRoot()
        compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
        compose.mainClock.advanceTimeByFrame()
        val first = (REACTION_WORDS.take(6).map { sharedWords(it) } + sharedWords("camp_react_more")).map(::bounds)
        first.forEachIndexed { n, button -> assertTrue("${n + 1}: ${button.right - button.left} by ${button.bottom - button.top}", button.right - button.left >= 40.dp && button.bottom - button.top >= 48.dp) }
        assertEquals(1, first.map { it.top }.distinct().size)
        assertTrue("left to right in order, More last", first.zipWithNext().all { (left, right) -> right.left >= left.right })
        REACTION_WORDS.drop(6).forEach { compose.onNodeWithContentDescription(sharedWords(it)).assertDoesNotExist() }
        // More: the other twelve in two rows of six under the first, in the list's order and in its columns, each as wide as
        // the first row's (the owner's three rows of 6, 4.4, rx2); the first row keeps its emoji, order and places across;
        // More becomes Fewer in its place.
        compose.onNodeWithContentDescription(sharedWords("camp_react_more")).performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription(sharedWords("camp_react_more")).assertDoesNotExist()
        val opened = (REACTION_WORDS.take(6).map { sharedWords(it) } + sharedWords("camp_react_fewer")).map(::bounds)
        assertEquals(first.map { it.left }, opened.map { it.left })
        assertEquals(1, opened.map { it.top }.distinct().size)
        val more = REACTION_WORDS.drop(6).map { bounds(sharedWords(it)) }.chunked(6)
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
        clear(2_500, listOf(sharedWords("camp_react_close"), sharedWords("camp_react_fewer")) + REACTION_WORDS.map { sharedWords(it) })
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
        compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
        compose.onNodeWithContentDescription(sharedWords("camp_react_more")).performClick()
        val picker = compose.onNodeWithTag(CAMP_PICKER_TAG).getBoundsInRoot()
        val emoji = (REACTION_WORDS.map { sharedWords(it) } + sharedWords("camp_react_fewer")).map { words -> compose.onNodeWithContentDescription(words).assertHasClickAction().getBoundsInRoot() }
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
        fun words(emoji: String) = sharedWords(REACTION_WORDS[Messages.CAMP_REACTIONS.indexOf(emoji)])
        fun bounds(emoji: String) = compose.onNodeWithContentDescription(words(emoji)).getBoundsInRoot()
        fun inOneRow(emoji: List<String>) = emoji.map(::bounds).let { row ->
            assertEquals(emoji.toString(), 1, row.map { it.top }.distinct().size)
            assertTrue(emoji.toString(), row.zipWithNext().all { (left, right) -> right.left >= left.right })
        }
        try {
            sent(mapOf("🥁" to 5, "🐷" to 3, "🔥" to 3, "🎸" to 1))
            compose.setContent { Shell(1f) { CoverAndPicker(312.dp) } }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
            // The most sent first, the fire before the pig face (both 3, the fire first in the list), the unsent after.
            inOneRow(listOf("🥁", "🔥", "🐷", "🎸", "❤️", "😂"))
            compose.onNodeWithContentDescription(words("🐖")).assertDoesNotExist()
            // Sent meanwhile, the pig now leads; the open row stays as it opened.
            sent(mapOf("🐖" to 9, "🥁" to 5))
            compose.waitForIdle()
            inOneRow(listOf("🥁", "🔥", "🐷", "🎸", "❤️", "😂"))
            compose.onNodeWithContentDescription(sharedWords("camp_react_more")).performClick()
            inOneRow(listOf("😮", "👏", "🤘", "🐖", "😡", "💃"))
            inOneRow(listOf("😭", "😢", "🤯", "🫶", "😴", "😎"))
            // Closed and opened again: the new order, and the others hidden until More.
            compose.onNodeWithContentDescription(sharedWords("camp_react_close")).performClick()
            compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
            inOneRow(listOf("🐖", "🥁", "❤️", "🔥", "😂", "😮"))
            compose.onNodeWithContentDescription(sharedWords("camp_react_more")).assertExists()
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
        fun left(emoji: String) = compose.onNodeWithContentDescription(sharedWords(REACTION_WORDS[Messages.CAMP_REACTIONS.indexOf(emoji)])).getBoundsInRoot().left
        try {
            sent(mapOf("🎸" to 7, "🐷" to 2))
            val restoration = StateRestorationTester(compose)
            restoration.setContent { Shell(1f) { CoverAndPicker(312.dp) } }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
            assertTrue(left("🎸") < left("🐷") && left("🐷") < left("❤️"))
            restoration.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
            compose.onNodeWithContentDescription(sharedWords("camp_react_close")).assertExists()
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
        val still = runBlocking { loader.execute(ImageRequest.Builder(activity).data(app.lyrify.sharedui.R.raw.reaction_love).build()) }
        assertTrue("$still", (still as SuccessResult).image is BitmapImage)
        val playing = runBlocking { loader.execute(reactionArtRequest(activity, app.lyrify.sharedui.R.raw.reaction_love)) }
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
        fun words(emoji: String) = sharedWords(REACTION_WORDS[Messages.CAMP_REACTIONS.indexOf(emoji)])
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
        val animated = Messages.CAMP_REACTIONS.filter { REACTION_ART[Messages.CAMP_REACTIONS.indexOf(it)] != app.lyrify.sharedui.R.drawable.reaction_pig_face }
        // A bubble plays its art over and over, as before.
        compose.waitForIdle()
        HuddleGraph.camp(activity).putReaction(CampReaction("cmVhY3Qtb25lLTEyMzQ1NA", "😂", 0))
        compose.waitForIdle()
        assertTrue("${art("😂")}", art("😂").decoderFactory is AnimatedImageDecoder.Factory && art("😂").repeatCount == AnimatedImageDrawable.REPEAT_INFINITE)
        // The first row, then all three: every one still.
        tap(sharedWords("camp_react"))
        animated.take(6).forEach { assertTrue("$it plays in the first row", still(it)) }
        tap(sharedWords("camp_react_more"))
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
        compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription(sharedWords("camp_react_more")).performClick()
        compose.mainClock.advanceTimeByFrame()
        val words = sharedWords(REACTION_WORDS[Messages.CAMP_REACTIONS.indexOf("🐷")])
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
        compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
        compose.onNodeWithTag(CAMP_PICKER_TAG).assertExists()
        camp(CampView())
        camp(hosting)
        compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
        compose.onNodeWithContentDescription(sharedWords("camp_react")).assertExists()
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
            compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithContentDescription(sharedWords(REACTION_WORDS[Messages.CAMP_REACTIONS.indexOf("🎸")])).assertExists()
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
            compose.waitForIdleAnyTime()
        }
        try {
            friends(kit)
            player()
            camp(member)
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription(sharedWords("camp_react"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertExists()
            friends(kit.copy(level = Messages.LYRICS_LEVEL - 1))
            compose.waitUntil(10_000) { compose.onAllNodesWithTag(CAMP_PICKER_TAG).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithContentDescription(sharedWords("camp_react_close")).assertDoesNotExist()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
            friends(kit)
            // The button is back, as either of the two: the picker open again would make it Close, and fail the next line.
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription(sharedWords("camp_react")) or hasContentDescription(sharedWords("camp_react_close"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(sharedWords("camp_react")).assertExists()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
        } finally {
            runBlocking { storage.change { before } }
        }
    }

    @Test
    fun aMembersPickerSaysItsHostOnAKjbBefore45NeedsAnUpdateForHeartsAndPhrasesTillTheHostUpdates() {
        val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(HuddleGraph.huddle(compose.activity)) as HuddleStorage
        val before = runBlocking { storage.state.first() }
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL - 1)
        val line = sharedWords("camp_host_old_social", "Kit")
        assertEquals("Kit needs a KJB update for hearts and phrases", line)
        fun host(friend: Friend) {
            runBlocking { assertTrue(storage.change { it.copy(friends = listOf(friend)) }) }
            compose.waitForIdleAnyTime()
        }
        try {
            host(kit)
            player()
            camp(member)
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription(sharedWords("camp_react"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertExists()
            compose.onNodeWithText(line).assertExists()
            compose.onNodeWithText(sharedWords("camp_celebrate")).assertDoesNotExist()
            // The host updates mid-Camp: the player's own campSocial turns the hearts and phrases on.
            host(kit.copy(level = Messages.SOCIAL_LEVEL))
            compose.waitUntil(10_000) { compose.onAllNodesWithText(sharedWords("camp_celebrate")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(line).assertDoesNotExist()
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
        compose.onNodeWithContentDescription(sharedWords("camp_react_more")).performClick()
        compose.waitForIdle()
        val box = compose.onNodeWithTag(CAMP).getBoundsInRoot()
        val picker = compose.onNodeWithTag(CAMP_PICKER_TAG).getBoundsInRoot()
        val first = compose.onNodeWithContentDescription(sharedWords(REACTION_WORDS[0])).getBoundsInRoot()
        val last = compose.onNodeWithContentDescription(sharedWords(REACTION_WORDS.last())).getBoundsInRoot()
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

    /**
     * 4.5 (the owner's mockup, design 5.1): in the real player of a Camp hosted here, the react button ends the title row,
     * at the player's right edge 24 dp in, beside the title and in its row; the title keeps the middle. At font 1 and 2.
     */
    private fun reactInTheTitleRow() {
        player()
        camp(hosting)
        val activity = compose.activity
        val width = compose.onRoot().getBoundsInRoot().right
        for (scale in listOf(1f, 2f)) {
            fontScale = scale
            compose.waitForIdle()
            val react = compose.onNodeWithContentDescription(sharedWords("camp_react")).getBoundsInRoot()
            val title = compose.onNodeWithText(TITLE).getBoundsInRoot()
            val at = "at font $scale, the react button at $react, the title at $title"
            assertEquals(at, (width - 24.dp).value, react.right.value, 1f)
            assertEquals(at, width.value / 2, ((title.left + title.right) / 2).value, 1f)
            assertTrue(at, react.left >= title.right - 0.5.dp)
            assertTrue(at, (react.top + react.bottom) / 2 in title.top..title.bottom)
        }
    }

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

    /**
     * 4.5 (design 5.1): in the real player of a Camp hosted here, the picker, its first row alone and all three rows, opens
     * from the title row's foot over the artist, the seek bar and the controls, never over the cover and never past the
     * Camp row's foot; whatever does not fit scrolls inside it, each emoji whole once scrolled to. The react button stays
     * where it is. A tap where Play is closes it and plays nothing; so does Back. At font 1 and 2, on a phone with
     * [navigation] and [gestures] at its foot when given.
     */
    private fun pickerFromTheTitleRow(navigation: Dp? = null, gestures: Dp = 0.dp) {
        navigation?.let { bottomInsets(it, gestures) }
        player()
        camp(hosting)
        val activity = compose.activity
        val density = compose.density
        fun bounds(words: String) = compose.onNodeWithContentDescription(words).getBoundsInRoot()
        for (scale in listOf(1f, 2f)) {
            fontScale = scale
            compose.waitForIdle()
            val react = bounds(sharedWords("camp_react"))
            val title = compose.onNodeWithText(TITLE).getBoundsInRoot()
            val cover = bounds(sharedWords("player_cover", TITLE))
            // The Camp row's foot: the queue's handle starts there; the screen's foot where a large font pushes it off.
            val handle = bounds(sharedWords("player_next_open", NEXT))
            val foot = if (handle.bottom > handle.top) handle.top else compose.onRoot().getBoundsInRoot().bottom
            val play = bounds(activity.getString(R.string.player_play))
            compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
            for (more in listOf(false, true)) {
                if (more) compose.onNodeWithContentDescription(sharedWords("camp_react_more")).performClick()
                compose.waitForIdle()
                val picker = compose.onNodeWithTag(CAMP_PICKER_TAG).getBoundsInRoot()
                val at = "at font $scale with ${if (more) "three rows" else "one row"}, the picker at $picker"
                // 8 dp under the title row (the mockup), so it never covers the close button, which reaches past the row.
                assertEquals("$at, the title at $title", (title.bottom + 8.dp).value, picker.top.value, 1f)
                assertTrue("$at, the cover at $cover", picker.top >= cover.bottom - 0.5.dp)
                assertTrue("$at, the Camp row's foot at $foot", picker.bottom <= foot + 0.5.dp)
                assertEquals(at, react, bounds(sharedWords("camp_react_close")))
                val cells = (if (more) REACTION_WORDS.map { sharedWords(it) } + sharedWords("camp_react_fewer") else REACTION_WORDS.take(6).map { sharedWords(it) } + sharedWords("camp_react_more"))
                cells.forEach { words ->
                    compose.onNodeWithContentDescription(words).performScrollTo()
                    val cell = bounds(words)
                    assertTrue("$at, $words at $cell", cell.left >= picker.left - 0.5.dp && cell.right <= picker.right + 0.5.dp && cell.top >= picker.top - 0.5.dp && cell.bottom <= picker.bottom + 0.5.dp)
                    assertTrue("$at, $words at $cell", cell.bottom - cell.top >= 48.dp - 0.5.dp)
                }
            }
            compose.onNodeWithContentDescription(sharedWords("camp_react_fewer")).performClick()
            compose.waitForIdle()
            // Play where the picker, its phrase row too, leaves it clear; else the cover, which a tap would turn to the lyrics.
            val tap = if (play.top >= compose.onNodeWithTag(CAMP_PICKER_TAG).getBoundsInRoot().bottom) play else cover
            compose.onRoot().performTouchInput { click(with(density) { Offset(((tap.left + tap.right) / 2).toPx(), ((tap.top + tap.bottom) / 2).toPx()) }) }
            compose.waitForIdle()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
            compose.onNodeWithContentDescription(activity.getString(R.string.player_play)).assertExists()
            compose.onNodeWithContentDescription(sharedWords("player_cover", TITLE)).assertExists()
            compose.onNodeWithContentDescription(sharedWords("camp_react")).performClick()
            compose.waitForIdle()
            compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
        }
    }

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
        compose.onNodeWithContentDescription(sharedWords(REACTION_WORDS[0])).performClick()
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
            Shell(1f, reading(flowOf(Settings()))) {
                var more by remember { mutableStateOf(true) }
                Box(Modifier.size(312.dp, 640.dp)) { CampReactionPicker(hosting, social, open = true, more, { more = it }, {}, Modifier) }
            }
        }
        fun bounds(words: String) = compose.onNodeWithContentDescription(words).assertHasClickAction().getBoundsInRoot()
        val hearts = HEART_WORDS.map { sharedWords(it) }
        val phrases = listOf(
            "camp_cue_riff", "camp_cue_solo", "camp_cue_up", "camp_cue_wait", "camp_cue_again", "camp_cue_who",
            "camp_cue_shit", "camp_cue_fuck", "camp_cue_fyeah", "camp_cue_holy", "camp_cue_damn",
        ).map { sharedWords(it) }
        val celebrate = listOf("🍻", "🤘").map { sharedWords("camp_celebrate_with", it) }
        compose.waitForIdle()
        hearts.forEach { compose.onNodeWithContentDescription(it).assertDoesNotExist() }
        phrases.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithText(sharedWords("camp_celebrate")).assertDoesNotExist()
        social = true
        compose.waitForIdle()
        // The hearts: under the other twelve, in the first row's columns and widths, 48 dp high, each named for TalkBack.
        val first = REACTION_WORDS.take(6).map { bounds(sharedWords(it)) }
        val row = hearts.map(::bounds)
        assertEquals(first.map { it.left }, row.map { it.left })
        assertEquals(first.map { it.right - it.left }, row.map { it.right - it.left })
        assertEquals(1, row.map { it.top }.distinct().size)
        row.forEach { heart -> assertTrue("$heart", heart.bottom - heart.top >= 48.dp) }
        assertTrue("under the other twelve", row[0].top >= bounds(sharedWords(REACTION_WORDS.last())).bottom)
        // Under them the phrases, one row that scrolls across: the six lines and the swear lines (Clean words off), no Skip? for
        // the host, then Celebrate with its two. Each a button 48 dp high.
        (phrases + celebrate).forEach { words ->
            val chip = compose.onNode(hasText(words) or hasContentDescription(words)).performScrollTo().assertHasClickAction().getBoundsInRoot()
            assertTrue("$words at $chip", chip.top >= row[0].bottom && chip.bottom - chip.top >= 48.dp - 0.5.dp)
        }
        compose.onNodeWithText(sharedWords("camp_celebrate")).assertExists()
        compose.onNodeWithText(sharedWords("camp_cue_skip")).assertDoesNotExist()
        compose.onNodeWithText(sharedWords("camp_cue_whoa")).assertDoesNotExist()
        // Fewer: the hearts go with the other twelve; the phrases stay.
        compose.onNodeWithContentDescription(sharedWords("camp_react_fewer")).performClick()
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
        compose.onNodeWithContentDescription(sharedWords("camp_react_more")).performClick()
        compose.onNodeWithContentDescription(sharedWords(HEART_WORDS[0])).performClick()
        compose.onNodeWithContentDescription(sharedWords(REACTION_WORDS[0])).performClick()
        compose.runOnIdle { assertTrue(open) }
        compose.onNodeWithText(sharedWords("camp_cue_riff")).performScrollTo().performClick()
        compose.runOnIdle { assertFalse(open) }
        compose.onNodeWithTag(CAMP_PICKER_TAG).assertDoesNotExist()
        open = true
        compose.onNodeWithContentDescription(sharedWords("camp_celebrate_with", "🍻")).performScrollTo().performClick()
        compose.runOnIdle { assertFalse(open) }
    }

    @Test
    fun theHeartsAndPhrasesScrollInsideAPickerTooShortForThemEachWholeOnceScrolledToAtTwiceTheFont() {
        // 4.5 (design 5.1): the picker never runs past its foot; its rows scroll inside it, the phrases across too.
        val activity = compose.activity
        compose.setContent {
            Shell(2f, reading(flowOf(Settings()))) {
                Box(Modifier.size(360.dp, 600.dp)) { CampPickerLayer(hosting, social = true, open = true, {}, top = 100, foot = 700) }
            }
        }
        compose.onNodeWithContentDescription(sharedWords("camp_react_more")).performClick()
        compose.waitForIdle()
        val picker = compose.onNodeWithTag(CAMP_PICKER_TAG).getBoundsInRoot()
        assertTrue("$picker", picker.bottom <= with(compose.density) { 700.toDp() } + 0.5.dp)
        val cells = HEART_WORDS.map { sharedWords(it) } + listOf("camp_cue_riff", "camp_cue_damn").map { sharedWords(it) } + sharedWords("camp_celebrate_with", "🤘")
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
        val loud = listOf("camp_cue_shit", "camp_cue_fuck", "camp_cue_fyeah", "camp_cue_holy", "camp_cue_damn").map { sharedWords(it) }
        val tame = listOf("camp_cue_whoa", "camp_cue_hellyeah", "camp_cue_noway").map { sharedWords(it) }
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
            compose.onNodeWithText(sharedWords("camp_cue_riff")).assertExists()
            clean(false)
            compose.waitForIdle()
            loud.forEach { compose.onNodeWithText(it).assertExists() }
            tame.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        } finally {
            clean(false)
        }
    }

    @Test
    fun aPickerOpenBeforeCleanWordsIsReadOffersNoSwearLine() {
        val read = MutableSharedFlow<Settings>(replay = 1)
        val loud = listOf("camp_cue_shit", "camp_cue_fuck", "camp_cue_fyeah", "camp_cue_holy", "camp_cue_damn").map { sharedWords(it) }
        compose.setContent {
            Shell(1f, reading(read)) {
                Box(Modifier.size(360.dp, 640.dp)) { CampReactionPicker(hosting, social = true, open = true, more = false, {}, {}, Modifier) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("camp_cue_riff")).assertExists()
        loud.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        listOf("camp_cue_whoa", "camp_cue_hellyeah", "camp_cue_noway").forEach { compose.onNodeWithText(sharedWords(it)).assertExists() }
        assertTrue(read.tryEmit(Settings(camp = CampSettings(cleanWords = false))))
        compose.waitForIdle()
        loud.forEach { compose.onNodeWithText(it).assertExists() }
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
            val skip = sharedWords("camp_cue_skip")
            shows(hasText(skip))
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
            compose.onNodeWithText(sharedWords("camp_cue_riff")).assertExists()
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
                CampSettingsSheet(hosts, who = sharedWords("camp_control_you"), rules = CampSettings(), lateMs = 0, keep = true, hostName = "Kit", cleanWords = false, onRules = {}, onKeep = {}, onLate = {}, onCleanWords = { cleaned = it }, onLeave = {}, onEnd = {}, onDismiss = {})
            }
        }
        for (host in listOf(true, false)) {
            hosts = host
            cleaned = null
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_clean_words"))).fetchSemanticsNodes().size == 1 }
            compose.onNode(hasText(sharedWords("camp_just_you")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).performScrollTo()
            val switch = compose.onNode(hasText(sharedWords("camp_clean_words")) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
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
            CampQueueRow(lantern, null, now = true, local = null, you = true, wait = CampWait.SAVE_ASK),
            CampQueueRow(CardSong("Juniper Glass", "Kestrel", null, 187_000), "Bramwick", now = false, local = here),
            CampQueueRow(CardSong("Copper Sky", "Kestrel", null, 187_000), "Bramwick", now = false, local = null, wait = CampWait.DOWNLOAD),
            CampQueueRow(CardSong("Tide Bell", "Rook Ellery", null, 190_000), null, now = false, local = null),
        )
        var asked = 0
        compose.setContent {
            Shell(1.5f) {
                CampQueueSheet(rows, "", onAdd = null, onPlay = null, onOut = null, onMove = null, reorder = null, handle = { _, _, _ -> }, onDismiss = {}, onSaveAsk = { asked++ })
            }
        }
        fun heart(words: String) = compose.onNode(hasContentDescription(words) and hasClickAction())
        fun heart(words: Int) = heart(activity.getString(words))
        try {
            val title = compose.onNodeWithText("Juniper Glass").getBoundsInRoot()
            val shown = heart(R.string.lib_favourite_song).getBoundsInRoot()
            assertTrue("after the words, whole on the phone: $shown", shown.left >= title.right && shown.right <= 360.dp)
            heart(R.string.lib_favourite_song).performClick()
            compose.waitUntil(10_000) { runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == here.ref.path } }
            heart(R.string.lib_unfavourite).assertExists()
            // The toast says what the heart says, with the download icon only for a song still to come (U2d0b-2: CampWait).
            for ((words, icon) in listOf(sharedWords("camp_wait_download") to R.drawable.ic_download, activity.getString(R.string.player_not_on_phone) to R.drawable.ic_info)) {
                heart(words).performClick()
                runCatching { compose.waitUntil(10_000) { toasts.current?.toast?.text == words } }
                assertEquals(Toast(words, icon), toasts.current?.toast)
            }
            compose.runOnIdle { assertEquals(0, asked) }
            heart(activity.getString(R.string.camp_save_ask)).performClick()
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
        fun hearts(words: String) = compose.onAllNodes(hasContentDescription(words) and hasClickAction()).fetchSemanticsNodes().size
        try {
            queue(send = true)
            compose.setContent { Shell(1f) { CampQueue(onClose = {}) } }
            compose.waitForIdle()
            assertTrue(hearts(sharedWords("camp_wait_download")) >= 1)
            assertEquals(0, hearts(activity.getString(R.string.player_not_on_phone)))
            queue(send = false)
            assertTrue(hearts(activity.getString(R.string.player_not_on_phone)) >= 1)
        } finally {
            camp(CampView())
        }
    }

    @Test
    fun aCampSongAPhoneThatPlaysOnlyWholeSongsHasNoRoomForSaysSoWholeInItsRowPlayingOrNextAndAndroidsRowsStay() {
        fun file(hash: String, stage: FileStage) = IncomingFile("file-$hash", null, lantern, SongFile(hash, "mp3", "file-$hash", "huddle.example", 4_000_000, parts = 1, expiresAt = Long.MAX_VALUE, key = "key", token = "token"), stage)
        val files = listOf(file("h-lantern", FileStage.NO_ROOM), file("h-copper", FileStage.NO_ROOM), file("h-tide", FileStage.RECEIVING)).associateBy { it.fileId }
        val next = listOf(CampSong(CardSong("Copper Sky", "Kestrel", null, 187_000), "h-copper", "s-kit"), CampSong(CardSong("Tide Bell", "Rook Ellery", null, 190_000), "h-tide", "s-kit"))
        var whole by mutableStateOf(true)
        fun hearts(words: String) = compose.onAllNodes(hasContentDescription(words) and hasClickAction()).fetchSemanticsNodes().size
        try {
            camp(member.copy(state = state.copy(playing = false, autoSend = true, next = next)))
            compose.setContent {
                key(whole) {
                    Shell(1.5f, graph = { app ->
                        object : UiGraph by app {
                            override val songFiles = object : SongFilesPort by app.songFiles {
                                override val incoming = MutableStateFlow(files)
                                override val playsArriving = !whole
                            }
                        }
                    }) { CampQueue(onClose = {}) }
                }
            }
            compose.waitForIdle()
            val rows = compose.onAllNodesWithText("No room on your phone for this song. Free up space for the next ones.", useUnmergedTree = true)
            rows.assertCountEquals(2)
            for (row in rows.fetchSemanticsNodes()) {
                val drawn = mutableListOf<TextLayoutResult>().also { row.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
                assertFalse("whole in ${drawn.lineCount} lines", drawn.hasVisualOverflow)
            }
            assertEquals(2 to 1, hearts(sharedWords("camp_not_saved_room")) to hearts(sharedWords("camp_wait_download")))
            compose.onAllNodesWithText("Kestrel", useUnmergedTree = true).assertCountEquals(0)

            whole = false
            compose.waitForIdle()
            rows.assertCountEquals(0)
            assertEquals(0 to 3, hearts(sharedWords("camp_not_saved_room")) to hearts(sharedWords("camp_wait_download")))
            compose.onAllNodesWithText("Kestrel", useUnmergedTree = true).assertCountEquals(1)
        } finally {
            camp(CampView())
        }
    }

    @Test
    fun aCampSongThatOnlyStreamsOnAFullAndroidPhoneKeepsItsArtistInTheQueue() {
        compose.setContent {
            Shell(1f) {
                CampQueueSheet(listOf(CampQueueRow(lantern, null, now = true, local = null, wait = CampWait.NO_ROOM)), "", onAdd = null, onPlay = null, onOut = null, onMove = null, reorder = null, handle = { _, _, _ -> }, onDismiss = {})
            }
        }
        compose.onNode(hasContentDescription(sharedWords("camp_not_saved_room")) and hasClickAction()).assertExists()
        compose.onNodeWithText(lantern.artist!!, useUnmergedTree = true).assertExists()
        compose.onNodeWithText(sharedWords("camp_no_room_row"), useUnmergedTree = true).assertDoesNotExist()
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
        val buttons = (listOf(sharedWords("camp_end"), sharedWords("player_queue")) + listOf(R.string.lib_favourite_song, R.string.camp_add_song).map(activity::getString) + sharedWords("player_more")).map { words ->
            compose.onNode(hasAnyAncestor(hasTestTag(CAMP)) and hasContentDescription(words)).getBoundsInRoot()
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
            val handle = compose.onNodeWithContentDescription(sharedWords("player_next_open", NEXT))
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
        val words = sharedWords("camp_getting", lantern.title, "Kit")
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
    fun theGettingBarReadsTheSongComingThroughTheGraphsSongFiles() {
        camp(member.copy(state = state.copy(serverMs = System.currentTimeMillis(), autoSend = false), filling = true))
        try {
            val file = SongFile("h-lantern", "mp3", "file-9", "huddle.example", 62L * FileSeal.RECORD_BYTES, parts = 4, expiresAt = Long.MAX_VALUE, key = "key", token = "token")
            val coming = MutableStateFlow(mapOf("file-9" to IncomingFile("file-9", null, lantern, file, FileStage.RECEIVING, got = 31)))
            compose.setContent {
                Shell(1f, graph = { app -> object : UiGraph by app { override val songFiles = object : SongFilesPort by app.songFiles { override val incoming = coming } } }) {
                    Box(Modifier.width(360.dp)) { CampBars() }
                }
            }
            val words = sharedWords("camp_getting", lantern.title, "Kit")
            runCatching { compose.waitUntil(5_000) { compose.onAllNodesWithText(words, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            compose.onNodeWithText(words, useUnmergedTree = true).assertExists()
        } finally {
            camp(CampView())
        }
    }

    @Test
    fun theCampEndedCardFindsTheRecapThroughTheGraphsCampLog() {
        val activity = compose.activity
        camp(CampView(CampPhase.ENDED, "camp-graph", "f-kit", "Kit"))
        try {
            compose.setContent {
                Shell(1f, graph = { app ->
                    object : UiGraph by app {
                        override val campLog = object : CampLog by app.campLog {
                            override suspend fun recapOf(campId: String): CampRecap? = CampRecap(campId, 1, 2, hosted = false).takeIf { campId == "camp-graph" }
                        }
                    }
                }) { CampCardHost(Modifier, start = true) }
            }
            runCatching { compose.waitUntil(5_000) { compose.onAllNodesWithText("CAMP ENDED").fetchSemanticsNodes().isNotEmpty() } }
            compose.onNodeWithText("CAMP ENDED").assertExists()
            compose.onNode(hasText(sharedWords("camp_see_recap")) and hasClickAction()).assertExists()
        } finally {
            camp(CampView())
        }
    }

    @Test
    fun inACampTheCoverTitleBarAndRowsAreWhereTheyAreOutOfOneAt360() = sameInACampAndOut()

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun inACampTheCoverTitleBarAndRowsAreWhereTheyAreOutOfOneAt412() = sameInACampAndOut()

    /**
     * The real player, out of a Camp and in the one hosted here, with the same song: the cover's size and place, the
     * title's, the progress bar's, Play's and the second row's heart are the same within 1 dp (the owner's 4.2 r7: in a
     * Camp the cover was wider and everything under it sat elsewhere), at font 1 and 1.5. End still asks first.
     */
    private fun sameInACampAndOut() {
        player()
        val activity = compose.activity
        for (scale in listOf(1f, 1.5f)) {
            fontScale = scale
            val places = listOf(CampView(), hosting).map { view ->
                camp(view)
                listOf(
                    compose.onNodeWithContentDescription(sharedWords("player_cover", TITLE)),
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
        compose.onNodeWithContentDescription(sharedWords("camp_end")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("camp_end_camp")).assertExists()
    }

    /** The real player with [played] playing from the first, at [fontScale]. */
    private fun player(played: List<SongRef> = songs, nav: Navigator = Navigator(NavState.start(DockTab.LIBRARY)), graph: (UiGraph) -> UiGraph = { it }) {
        val core = PlayerGraph.core(compose.activity)
        // The queues are read off the main thread, and handed back through the main looper (QueueUndoTest).
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        compose.runOnUiThread { core.change { QueueBook().play(played, 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book } }
        compose.setContent { Shell(fontScale, graph, nav) { key(fontScale) { PlayerView(Settings()) } } }
        compose.waitForIdle()
    }

    /**
     * Sent to you's cards played with this phone in [view]'s Camp: Kit's card of two songs here and one of a song
     * not here, which [check]'s note says. [check] plays them ([play]) over the Camp's sheets; the Camp ends after.
     */
    private fun cardsPlayed(view: CampView, check: (play: () -> Unit, note: String) -> Unit) {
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
            val play = { compose.runOnIdle { playCards(AndroidUiGraph(activity, activity.resources, toasts), activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) } }
            check(play, sharedPlural("huddle_cards_skipped", 1, "1"))
        } finally {
            camp(CampView())
        }
    }

    private fun sheetShows() = compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_just_me"))).fetchSemanticsNodes().isNotEmpty() }

    /** [note] shows and New's write lands, each once: after a settle, no second of either. */
    private fun saidAndOpenedOnce(note: String, written: Int) {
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
    private fun camp(view: CampView) {
        HuddleGraph.camp(compose.activity).putView(view)
        compose.waitForIdleAnyTime()
    }

    /** [book] as this phone's queues, once the player shows them: what a Camp says as it goes depends on a song loaded. */
    private fun queues(book: QueueBook) {
        val core = PlayerGraph.core(compose.activity)
        compose.waitUntil("the queues are read", 30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        compose.runOnUiThread { core.change { book } }
        compose.waitUntil("the player shows the queues", 30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            PlayerGraph.connection(compose.activity).ui.value?.queue?.id == book.currentId
        }
    }

    /** [songs] playing from the first. */
    private val songsPlaying get() = QueueBook().play(songs, 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book

    /** The toast says [words]. */
    private fun says(words: String) {
        runCatching {
            compose.waitUntil("\"$words\" is said", 10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == words
            }
        }
        assertEquals("said, with the Camp ${HuddleGraph.camp(compose.activity).view.value.phase}", words, toasts.current?.toast?.text)
    }

    /** A phone with Android's [navigation] bar and [gestures] area at its foot, drawn edge to edge as KJB is. */
    private fun bottomInsets(navigation: Dp, gestures: Dp) = compose.runOnUiThread {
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
    private fun streaming(streams: Map<String, String>) {
        HuddleGraph.files(compose.activity).putStreaming(streams)
        compose.waitForIdleAnyTime()
    }

    /**
     * A temporary copy of the song of [hash] downloading as [fileId] (fx14), in the app's song files' book as a fetch puts
     * it there; its host is no server of the app's, so nothing downloads and the test moves it on with [incoming].
     */
    private fun temporary(fileId: String, hash: String) {
        val file = SongFile(hash, "mp3", fileId, "huddle.example", 4_000_000, parts = 1, expiresAt = Long.MAX_VALUE, key = "key", token = "token")
        incoming(mapOf(fileId to IncomingFile(fileId, null, lantern, file, FileStage.WAITING, at = System.currentTimeMillis(), temporary = true)))
    }

    /**
     * The app's song files received, as its downloads set them: the files live on past the test, so it ends with none. The
     * app's start of them, once as they are made, drops a Camp's temporary copies and rows with no time (at = 0), and
     * the end of a Camp left before drops temporary copies too, so they are set once both ran. That end is stored under
     * the Camp's lock: with the lock free, one that had taken it is stored. A leave of an earlier test's that has yet to
     * take it finds another Camp ([campId]) and drops nothing.
     */
    private fun incoming(files: Map<String, IncomingFile>) {
        val graph = HuddleGraph.files(compose.activity)
        noCampEnds()
        val unread = SongFiles::class.java.getDeclaredField("unstarted").apply { isAccessible = true }.getBoolean(graph)
        // A start that threw counts as cancelled (kotlinx's Job).
        assertFalse("the song files' start threw or could not read their book: it did not drop what it should, or runs again and drops these", unread || HuddleGraph.filesStart!!.isCancelled)
        runBlocking { graph.putIncoming(files.values.toList()) }
        compose.waitForIdleAnyTime()
        assertEquals("the song files set, still there", files.keys, graph.incoming.value.keys)
    }

    /** Waits until the app's song files have started and no Camp's end is under way ([incoming] says why). */
    private fun noCampEnds() {
        val ending = SongFiles::class.java.getDeclaredField("ending").apply { isAccessible = true }
        val lock = Camp::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(HuddleGraph.camp(compose.activity)) as Mutex
        compose.waitUntil("the start of the app's song files and the end of the last Camp's", 30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            HuddleGraph.filesStart?.isCompleted == true && !lock.isLocked && (ending.get(HuddleGraph.files(compose.activity)) as Job?)?.isCompleted != false
        }
    }

    @Test
    fun aLeaveTheLastTestLeftBehindDropsNoTemporaryCopyOfThisTestsCamp() {
        // It has read its Camp's id and not yet taken the Camp's lock (held at its read of Huddle), so nothing here can wait for it.
        val camp = HuddleGraph.camp(compose.activity)
        val link = Camp::class.java.getDeclaredField("link").apply { isAccessible = true }
        val real = link.get(camp) as CampLink
        val held = CompletableDeferred<Unit>()
        camp(CampPlayerLayoutTest().member)
        link.set(camp, object : CampLink by real { override suspend fun huddle() = held.await().let { real.huddle() } })
        val late = CoroutineScope(Dispatchers.Unconfined).launch { camp.leave() }
        link.set(camp, real)
        try {
            outOfTheCamp()
            camp(member)
            temporary("file-9", "h-lantern")
            assertFalse("the leave is held before the lock", late.isCompleted)
            held.complete(Unit)
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                late.isCompleted
            }
            noCampEnds()
            assertEquals("this Camp's copy, still there", setOf("file-9"), HuddleGraph.files(compose.activity).incoming.value.keys)
        } finally {
            held.complete(Unit)
        }
    }

    /** Sense audit M-7: a live Camp plays at its own speed and never moves to or loops a part (PlaybackExtras.kt). */
    @Test
    fun inACampWrensOwnSpeedAndAbChipsAreLeftOut() {
        val extras = PlayerGraph.extras(compose.activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            extras.ready.value
        }
        val ui = ui(own)
        var camp by mutableStateOf(false)
        try {
            compose.runOnUiThread { extras.change { it.copy(usual = Speed(1.25f), part = AbPart(own, 10_000, 20_000)) } }
            compose.setContent { Shell(1f) { ExtrasChips(ui, extras, camp, onSpeed = {}, onSleep = {}, onStopPart = {}) } }
            val speed = sharedWords("speed_value", speedNumber(1.25f))
            val part = sharedWords("part_chip")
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

    @After
    fun outOfTheCamp() {
        camp(CampView())
        streaming(emptyMap())
        incoming(emptyMap())
        // The hearts tapped here outlive a test, and this class.
        runBlocking { LibraryGraph.playlists(compose.activity).update { PlaylistsState() } }
    }

    @Test
    fun theCampQueueSaysWhoAddedEachSongAfterItsArtistOnOneLineWithAHeartForTheirFavourites() {
        // v4.3 qi1, the owner on 4.2: "add info about the song from whom and is in favourite for this person".
        val long = CardSong("Harbour Bells", "The Made-up Saltmarsh Choir and Orchestra of Very Long Names", null, 233_000)
        val rows = listOf(
            // Your own add, one of your favourites when you added it.
            campQueueRow(CampSong(lantern, "h-lantern", "s-wren", favourite = true), CampView(), HuddleState(name = "Wren", self = "s-wren"), now = true, local = null),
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
        compose.onNodeWithText("· " + compose.activity.getString(R.string.camp_added_by, "Bramwick"), useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription(sharedWords("camp_in_favourites", "Bramwick"), useUnmergedTree = true).assertDoesNotExist()
        // The one small heart is on Juniper's add: a heart on your own would name nobody.
        compose.onNodeWithContentDescription(sharedWords("camp_in_favourites", ""), useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Rook Ellery", useUnmergedTree = true).assertExists()
        // A long artist is cut on its one line, never who added it, and the heart after them stays in sight (360 dp, font 1.5).
        fun layout(words: String) = mutableListOf<TextLayoutResult>().also { compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
        assertEquals(1, layout(long.artist!!).lineCount)
        assertTrue(layout(long.artist!!).isLineEllipsized(0))
        assertFalse(layout("· " + compose.activity.getString(R.string.camp_added_by, "Juniper")).isLineEllipsized(0))
        val heart = compose.onNodeWithContentDescription(sharedWords("camp_in_favourites", "Juniper"), useUnmergedTree = true).getBoundsInRoot()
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
                CampQueueSheet(listOf(CampQueueRow(lantern, null, now = playing, local = null)), "", end = sharedWords("camp_ran_out_text"), onAdd = null, onPlay = null, onOut = null, onMove = null, reorder = null, handle = { _, _, _ -> }, onDismiss = {})
            }
        }
        val ended = compose.onRoot().captureToImage().asAndroidBitmap()
        playing = false
        assertTrue("drawn as the song playing", ended.sameAs(compose.onRoot().captureToImage().asAndroidBitmap()))
    }

    /**
     * The Camp's reactions as the player lays them out (PlayerScreen.kt) on a phone 48 dp wider than the [side] dp [cover]:
     * the react button ending the row under it (4.5), the picker it opens hanging from that row over 220 dp of the details.
     */
    @Composable
    private fun CoverAndPicker(side: Dp, cover: @Composable () -> Unit = {}) {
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

    private fun queuePane() = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, compose.activity.getString(R.string.queue_title)))

    @Test
    fun eachCampMomentSaysSection10sWordsFromItsSendersFaceForItsTimeAndTalkBackHearsJoinsLeavesDedicationsAndTheNewHost() {
        // 4.5 (design 2.6, 5.2 and 10): you are Wren; your own moments are You, one by no one nobody's.
        val resources = compose.activity.resources
        val auk = CampFace("Auk", "f-auk", you = false, host = false, away = false)
        val wren = CampFace("Wren", "s-wren", you = true, host = true, away = false)
        fun note(moment: CampMoment, clean: Boolean = false, social: Boolean = true, self: String? = "s-wren") = runBlocking { campNote(moment, self, clean, social, { self -> mapOf("s-auk" to auk, "s-wren" to wren)[self] }, BYE_WORDS.map { getString(it) }) }
        assertEquals(CampNote("Auk's in 🤘", auk, 3_400, announce = true, reply = "hello"), note(CampMoment.Joined("camp-1", "s-auk")))
        // Say hi only where its cue goes: a Camp whose host is on 4.4 has no social side.
        assertEquals(CampNote("Auk's in 🤘", auk, 3_400, announce = true), note(CampMoment.Joined("camp-1", "s-auk"), social = false))
        assertEquals(CampNote("Auk left: Rock on 🤘", auk, 3_400, announce = true), note(CampMoment.Left("camp-1", "s-auk", "rock")))
        assertEquals(CampNote("Auk left", auk, 3_400, announce = true), note(CampMoment.Left("camp-1", "s-auk", null)))
        // An unknown code reads as none.
        assertEquals("Auk left", note(CampMoment.Left("camp-1", "s-auk", "later"))?.words)
        assertEquals(CampNote("Auk: Grabbing a drink 🍺", auk, 3_400), note(CampMoment.Break("camp-1", "s-auk")))
        assertEquals(CampNote("You: Grabbing a drink 🍺", wren, 3_400), note(CampMoment.Break("camp-1", "s-wren")))
        // Your own, made while this phone does not know who it is.
        assertEquals(CampNote("You: Grabbing a drink 🍺", null, 3_400), note(CampMoment.Break("camp-1", null), self = null))
        // From one the host lists as no one: a phrase says its words with no face, the rest nothing.
        assertEquals(CampNote("Turn it up 🔊", null, 3_400), note(CampMoment.Said("camp-1", null, "up")))
        assertEquals(
            List(5) { null },
            listOf(CampMoment.Break("camp-1", null), CampMoment.Back("camp-1", null), CampMoment.Celebrated("camp-1", null, "cheers"), CampMoment.Thanked("camp-1", null, "h-lantern"), CampMoment.Dedicated("camp-1", null, "s-wren", null, "h-lantern")).map { note(it)?.words },
        )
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
        assertNull(note(CampMoment.Said("camp-1", "s-moss", "up")))
        assertEquals("Say hi 🤘", sharedWords("camp_say_hi"))
        assertEquals("❤️ Thanks", sharedWords("camp_thanks"))
    }

    @Test
    fun whoMovedTheSongSaysItInTheCampsRockWordsFromTheirFaceWithThePlaceAsThePlayerShowsIt() {
        // Who moved: a Next, a Previous, a pick from the Camp queue or a seek, from the mover's face for a bubble's time.
        val auk = CampFace("Auk", "f-auk", you = false, host = false, away = false)
        val rook = CampFace("Rook", "f-rook", you = false, host = false, away = false)
        fun note(moment: CampMoment) = runBlocking { campNote(moment, "s-wren", clean = false, social = true, { self -> mapOf("s-auk" to auk, "s-rook" to rook)[self] }, emptyList()) }
        // TalkBack hears each, as a join; the name gives way in a narrow bubble before the words, a pick's title may be cut.
        assertEquals(CampNote("Auk skipped the track ⏭", auk, 3_400, announce = true, name = "Auk"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.NEXT)))
        assertEquals(CampNote("Auk spun it back a track ⏮", auk, 3_400, announce = true, name = "Auk"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.PREVIOUS)))
        assertEquals(CampNote("Auk cued up Paper Lantern 🎸", auk, 3_400, announce = true, name = "Auk", title = "Paper Lantern"), note(CampMoment.Moved("camp-1", "s-auk", null, song = lantern)))
        // A skip the host (Auk here) let a member have: theirs, from their face; yours as "You"; the host's for one unknown.
        assertEquals(CampNote("Rook called the skip ⏭", rook, 3_400, announce = true, name = "Rook"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.NEXT, asked = "s-rook")))
        assertEquals("You called the skip ⏭", note(CampMoment.Moved("camp-1", "s-auk", CampAction.NEXT, asked = "s-wren"))?.words)
        assertEquals(CampNote("Auk skipped the track ⏭", auk, 3_400, announce = true, name = "Auk"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.NEXT, asked = "s-gone")))
        assertEquals(CampNote("Auk jumped to 1:23", auk, 3_400, announce = true, name = "Auk"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.SEEK, 83_000)))
        // A Previous that started the song again comes as a seek to its start (Camp's fold), as a drag to 0:00 does.
        assertEquals(CampNote("Auk ran it back from the top 🔁", auk, 3_400, announce = true, name = "Auk"), note(CampMoment.Moved("camp-1", "s-auk", CampAction.SEEK, 0)))
        assertEquals("0:00 on the clock is the top", "Auk ran it back from the top 🔁", note(CampMoment.Moved("camp-1", "s-auk", CampAction.SEEK, 999))?.words)
        assertEquals("Auk jumped to 0:01", note(CampMoment.Moved("camp-1", "s-auk", CampAction.SEEK, 1_000))?.words)
        assertEquals("past an hour, as the player's clock", "Auk jumped to 1:02:03", note(CampMoment.Moved("camp-1", "s-auk", CampAction.SEEK, 3_723_000))?.words)
        assertNull("someone this phone never knew", note(CampMoment.Moved("camp-1", "s-gone", CampAction.NEXT)))
    }

    @Test
    fun whoMovedWithTheLongestNameAndTitleOffTheWireStaysInItsBubbleUnderTheBandAtMostTwoLinesWithNoMarkThatReordersIt() {
        // The name and a pick's title as a member's state brings them (Cards.kt cleans and caps both); the bubble's words
        // are two lines at most, cut with an ellipsis (CampBubble).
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
        fun note(moment: CampMoment) = runBlocking { campNote(moment, "s-wren", clean = false, social = true, { self -> mapOf("s-long" to long, "s-kit" to kit)[self] }, emptyList()) }.also { assertNotNull("no words for $moment", it) }!!
        var shown by mutableStateOf<IndexedValue<CampNote>?>(null)
        compose.setContent {
            Shell(1f) {
                // With room for the bubble under the band, else the window cuts it off.
                Box(Modifier.size(360.dp, 240.dp)) {
                    CampBand(sharedWords("camp_yours"), CampSync.Live(3), sharedWords("camp_control_you"), "", faces(0) + listOf(long, kit), onClose = {}, onSettings = {}, onMembers = {}, note = shown)
                }
            }
        }
        fun bubble(note: CampNote): DpRect {
            shown = IndexedValue((shown?.index ?: 0) + 1, note)
            compose.waitForIdle()
            return compose.onNodeWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).getBoundsInRoot()
        }
        val one = bubble(note(CampMoment.Moved("camp-1", "s-kit", CampAction.NEXT)))
        val marks = "\u061C\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"
        for (moment in listOf(CampMoment.Moved("camp-1", "s-long", CampAction.NEXT), CampMoment.Moved("camp-1", "s-long", null, song = wire.moved!!.song))) {
            val words = note(moment).words
            assertTrue(words, words.startsWith("Auk x") && words.none { it.isISOControl() || it in marks })
            val box = bubble(note(moment))
            assertTrue("in the width: $box", box.left >= 0.dp && box.right <= 360.dp)
            // One line of labelLarge is 20 sp: a second at most, never a third.
            assertTrue("two lines at most: $box against one line's $one", box.bottom - box.top <= one.bottom - one.top + 20.5.dp)
        }
        // What they did is drawn to its last letter: another there makes another picture.
        fun drawn(note: CampNote): Bitmap {
            compose.runOnIdle { shown = IndexedValue(shown!!.index + 1, note) }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(1_000)
            return compose.onNodeWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).captureToImage().asAndroidBitmap()
        }
        // Held while it shows: left to run, it has faded by the time the clock is idle.
        compose.mainClock.autoAdvance = false
        for ((moment, last, other) in listOf(
            Triple(CampMoment.Moved("camp-1", "s-long", CampAction.NEXT), "⏭", "⏮"),
            Triple(CampMoment.Moved("camp-1", "s-long", CampAction.SEEK, 83_000), "1:23", "1:28"),
            Triple(CampMoment.Moved("camp-1", "s-long", null, song = wire.moved!!.song), "cued up", "cued uq"),
        )) {
            val note = note(moment)
            assertTrue(last, last in note.words)
            assertTrue("the same words, the same picture", drawn(note).sameAs(drawn(note)))
            assertFalse("$last is drawn", drawn(note).sameAs(drawn(note.copy(words = note.words.replace(last, other)))))
        }
    }

    @Test
    fun whoMovedAtTwiceTheTextSizeCutsTheLongestNameNeverWhatTheyDidEitherDirection() {
        // A 40-character name at 2x text: the name ends in "…" so the words that say what they did always show whole, a
        // pick's up to its song; a short name stays as it is.
        var direction by mutableStateOf(LayoutDirection.Ltr)
        var shown by mutableStateOf<IndexedValue<CampNote>?>(null)
        lateinit var measurer: TextMeasurer
        lateinit var style: TextStyle
        lateinit var density: Density
        val long = CampFace("W".repeat(Invites.NAME_MAX), "s-long", you = false, host = false, away = false)
        val arabic = CampFace("\u0639".repeat(Invites.NAME_MAX), "s-arabic", you = false, host = false, away = false)
        // Each guitar is a character of two halves.
        val guitars = CampFace("🎸".repeat(Invites.NAME_MAX / 2), "s-guitars", you = false, host = false, away = false)
        val kit = CampFace("Kit", "s-kit", you = false, host = false, away = false)
        fun note(moment: CampMoment) = runBlocking { campNote(moment, "s-wren", clean = false, social = true, { self -> listOf(long, arabic, guitars, kit).firstOrNull { it.key == self } }, emptyList()) }.also { assertNotNull("no words for $moment", it) }!!
        compose.setContent {
            Shell(2f) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    measurer = rememberTextMeasurer()
                    style = MaterialTheme.typography.labelLarge
                    density = LocalDensity.current
                    // With room for the bubble under the band, else the window cuts it off.
                    Box(Modifier.size(360.dp, 240.dp)) {
                        CampBand(sharedWords("camp_yours"), CampSync.Live(3), sharedWords("camp_control_you"), "", faces(0) + listOf(long, arabic, guitars, kit), onClose = {}, onSettings = {}, onMembers = {}, note = shown)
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
            for (face in listOf(long, arabic, guitars)) {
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
                        if ("…" in words) assertFalse("right to left $rtl, $room: no half of a character before the dots, $words", words.substringBefore("…").last().isHighSurrogate())
                    }
                    val box = bubble(note)
                    assertTrue("right to left $rtl: in the width, $box", box.left >= 0.dp && box.right <= 360.dp)
                    assertTrue("right to left $rtl: two lines at most, $box against two lines' $two", box.bottom - box.top <= two.bottom - two.top + 0.5.dp)
                }
            }
            assertTrue("40 W's give way at 280 dp", "…" in campWords(note(CampMoment.Moved("camp-1", long.key, CampAction.NEXT)), measurer, style, with(density) { 280.dp.roundToPx() }))
            assertEquals("a short name stays whole", "Kit skipped the track ⏭", campWords(note(CampMoment.Moved("camp-1", "s-kit", CampAction.NEXT)), measurer, style, with(density) { 280.dp.roundToPx() }))
            // As the bubble lays it out, two lines cut with dots: at no width do its dots eat into what they did.
            val pick = note(CampMoment.Moved("camp-1", long.key, null, song = lantern.copy(title = "Harbour".repeat(20))))
            val eaten = (200..340 step 4).filter { room ->
                val px = with(density) { room.dp.roundToPx() }
                val words = campWords(pick, measurer, style, px)
                measurer.measure(words.substringBefore(pick.title!!) + "…", style, TextOverflow.Ellipsis, maxLines = 2, constraints = Constraints(maxWidth = px)).hasVisualOverflow
            }
            assertEquals("right to left $rtl, the widths in dp whose dots eat into what they did", emptyList<Int>(), eaten)
            // What the bubble draws: the cut name, never the whole words that end before what they did.
            fun drawn(note: CampNote): Bitmap {
                compose.runOnIdle { shown = IndexedValue(shown!!.index + 1, note) }
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(1_000)
                return compose.onNodeWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).captureToImage().asAndroidBitmap()
            }
            // Held while it shows: left to run, it has faded by the time the clock is idle.
            compose.mainClock.autoAdvance = false
            val skips = listOf(long, kit).map { note(CampMoment.Moved("camp-1", it.key, CampAction.NEXT)) }
            assertEquals("right to left $rtl, the bubble's own words", listOf(false, true), skips.map { drawn(it).sameAs(drawn(it.copy(name = null))) })
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun aMoveNeverTakesADedicationsBubbleNorItsThanksAndADedicationTakesAMovesWhichTalkBackHears() {
        inTheAppsCamp { readingNotes { notes, down ->
            camp(hosting)
            compose.mainClock.autoAdvance = false
            compose.setContent { Shell(1f) { CampHeader(rememberCampView(), onClose = {}, onSettings = {}, onMembers = {}) } }
            compose.mainClock.advanceTimeBy(500)
            val thanks = hasText(sharedWords("camp_thanks")) and hasClickAction()
            // A move's bubble speaks from its live region, as a join's does.
            val skipped = hasContentDescription(sharedWords("camp_moved_next", "Auk"))
            fun shown(matcher: SemanticsMatcher) = compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            val drink = sharedWords("camp_drink_said", "Auk")
            // Its words come off the main thread, so the bubble's time counts from the frame that shows it.
            fun say(moment: CampMoment, what: SemanticsMatcher) {
                said(moment)
                compose.waitUntil(5_000) {
                    compose.mainClock.advanceTimeByFrame()
                    shown(what)
                }
            }
            // Dedication first: a move while it shows says nothing, its bubble and its Thanks there till the note after the move.
            say(CampMoment.Dedicated(campId, "s-auk", "s-wren", null, "h-lantern"), thanks)
            compose.mainClock.advanceTimeBy(1_000)
            saidAndTaken(CampMoment.Moved(campId, "s-auk", CampAction.NEXT), notes)
            assertEquals("the dedication with its Thanks, no skip", listOf("thanks" to false, null to true), notes.map { it.reply to (it.words == drink) })
            assertEquals("bubbles taken down as the skip came to a dedication", emptyList<String>(), down.map { it.words })
            // Move first: it shows, and a dedication of the song it moved to takes its place for its whole time.
            say(CampMoment.Moved(campId, "s-auk", CampAction.NEXT), skipped)
            say(CampMoment.Dedicated(campId, "s-auk", "s-wren", null, "h-bell"), thanks)
            assertFalse(shown(skipped))
            compose.mainClock.advanceTimeBy(8_500)
            assertTrue("8.5 s in, the dedication with its Thanks", shown(thanks))
            compose.waitUntil(10_000) {
                compose.mainClock.advanceTimeByFrame()
                !shown(thanks)
            }
            // A join's Say hi stays under the finger too.
            val hi = hasText(sharedWords("camp_say_hi")) and hasClickAction()
            say(CampMoment.Joined(campId, "s-auk"), hi)
            saidAndTaken(CampMoment.Moved(campId, "s-auk", CampAction.NEXT), notes)
            assertEquals("the join with its Say hi, no skip", listOf("hello" to false, null to true), notes.takeLast(2).map { it.reply to (it.words == drink) })
            assertFalse("the Say hi taken down as the skip came", down.any { it.reply == "hello" })
            // So does a dedication to someone else, which has no button.
            val dedicated = hasContentDescription(sharedWords("camp_dedicated", "Auk", sharedWords("camp_you")))
            say(CampMoment.Dedicated(campId, "s-wren", "s-auk", null, "h-lantern"), dedicated)
            saidAndTaken(CampMoment.Moved(campId, "s-auk", CampAction.NEXT), notes)
            assertEquals("your dedication, no skip", listOf(true to false, false to true), notes.takeLast(2).map { it.dedication to (it.words == drink) })
            assertFalse("your dedication taken down as the skip came", down.any { it.dedication && it.reply == null })
        } }
    }

    @Test
    fun aMoveToldWhileKjbIsStoppedOrStillShowingAsItStopsIsNeverShownWhenItOpensAgainADedicationIs() {
        inTheAppsCamp { readingNotes { notes, _ ->
            camp(hosting)
            compose.mainClock.autoAdvance = false
            compose.setContent { Shell(1f) { CampHeader(rememberCampView(), onClose = {}, onSettings = {}, onMembers = {}) } }
            compose.mainClock.advanceTimeBy(500)
            val thanks = hasText(sharedWords("camp_thanks")) and hasClickAction()
            val skipped = hasContentDescription(sharedWords("camp_moved_next", "Auk"))
            fun shown(matcher: SemanticsMatcher) = compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            fun comes(what: SemanticsMatcher): Boolean = runCatching {
                compose.waitUntil(2_000) {
                    compose.mainClock.advanceTimeByFrame()
                    shown(what)
                }
            }.onFailure { if (it !is ComposeTimeoutException) throw it }.isSuccess
            fun whileStopped(told: () -> Unit = {}) {
                compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
                told()
                compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            }
            whileStopped { saidAndTaken(CampMoment.Moved(campId, "s-auk", CampAction.NEXT), notes) }
            assertEquals("a skip told while stopped", listOf(sharedWords("camp_drink_said", "Auk")), notes.map { it.words })
            said(CampMoment.Moved(campId, "s-auk", CampAction.NEXT))
            assertTrue("a skip told while open", comes(skipped))
            whileStopped()
            compose.mainClock.advanceTimeByFrame()
            assertFalse("its bubble, once stopped", shown(skipped))
            whileStopped {
                said(CampMoment.Dedicated(campId, "s-auk", "s-wren", null, "h-lantern"))
                compose.waitUntil(10_000) {
                    compose.mainClock.advanceTimeByFrame()
                    notes.last().dedication
                }
            }
            assertTrue("a dedication told while stopped", comes(thanks))
            whileStopped()
            compose.mainClock.advanceTimeByFrame()
            assertTrue("its bubble and its Thanks, once stopped", shown(thanks))
        } }
    }

    @Test
    fun whoMovedIsShownByTheNameThisPhoneGaveThemThenTheirStandInThenTheirOwn() {
        val friends = listOf(
            Friend("f-auk", "Auk", "o-auk", "i-auk", "ok", "ik", "j-auk", addedAt = 1, self = "s-auk", rename = "Birdie", taken = "Auk B"),
            Friend("f-kit", "Auk", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", taken = "Auk 2"),
        )
        headerReading(flowOf(HuddleState(name = "Wren", self = "s-wren", friends = friends))) { notes ->
            // Rook is no friend of this phone's: the name the host's list has.
            camp(hosting.copy(state = state.copy(members = listOf("Auk B" to "s-auk", "Auk 2" to "s-kit", "Rook" to "s-rook").map { (name, self) -> CampMember(name, CampMemberState.LISTENING, self) })))
            compose.waitForIdle()
            for (self in listOf("s-auk", "s-kit", "s-rook")) said(CampMoment.Moved(campId, self, CampAction.NEXT))
            compose.waitUntil(5_000) {
                compose.waitForIdle()
                notes.size == 3
            }
            assertEquals(listOf("Birdie", "Auk 2", "Rook").map { sharedWords("camp_moved_next", it) }, notes.map { it.words })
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
                    CampBand(sharedWords("camp_yours"), CampSync.Live(guests + 1), sharedWords("camp_control_you"), "", faces(guests), onClose = {}, onSettings = {}, onMembers = {}, note = note)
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
        compose.onNode(hasText(sharedWords("camp_say_hi")) and hasClickAction()).performClick()
        // A dedication to you stays 9 s.
        note = IndexedValue(3, CampNote("Auk dedicates this to you", auk, 9_000, announce = true, reply = "thanks", dedication = true))
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(listOf("Auk dedicates this to you"), live())
        compose.mainClock.advanceTimeBy(8_800)
        compose.onNode(hasText(sharedWords("camp_thanks")) and hasClickAction()).performClick()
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
        line = sharedWords("camp_closing_show")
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
        fun cover(name: String) = compose.onNodeWithContentDescription(sharedWords("player_cover", name)).getBoundsInRoot()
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
        val wants = sharedWords("camp_skip_wants", 2, 4)
        val keep = compose.onNode(hasText(sharedWords("camp_keep")) and hasClickAction())
        camp.attach(noted)
        try {
            compose.setContent {
                Shell(1f) {
                    CampBars()
                    CampAnswerSheets(rememberCampView())
                }
            }
            asked(auk)
            compose.onNodeWithText(sharedWords("camp_skip_wants", 1, 4)).assertExists()
            asked(auk, kit)
            compose.onNodeWithText(wants).assertExists()
            compose.onNodeWithText(sharedWords("camp_skip_asked", ListFormatter.getInstance().format(listOf("Auk", "Kit")))).assertExists()
            keep.performClick()
            compose.waitUntil(5_000) { camp.view.value.skipAsks.isEmpty() }
            compose.onNodeWithText(wants).assertDoesNotExist()
            asked(auk, kit)
            compose.onNode(hasText(sharedWords("camp_skip")) and hasClickAction()).performClick()
            compose.waitUntil(5_000) { noted.controls == listOf(CampAction.NEXT) }
            compose.onNodeWithText(wants).assertDoesNotExist()
            // One listening, the other away: one ask is all of them.
            asked(auk, members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Kit", CampMemberState.STEPPED_OUT, "s-kit")))
            compose.onNodeWithText(sharedWords("camp_skip_wants", 1, 3)).assertExists()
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
        val suggests = sharedWords("camp_suggests", "Auk", "Brass Bell")
        compose.setContent { Shell(1f) { CampBars() } }
        camp(hosting.copy(suggestions = listOf(bell)))
        compose.onNodeWithText(suggests).assertExists()
        compose.onNode(hasText(activity.getString(R.string.camp_not_now)) and hasClickAction()).performClick()
        compose.waitUntil(5_000) { camp.view.value.suggestions.isEmpty() }
        compose.onNodeWithText(suggests).assertDoesNotExist()
        camp(hosting.copy(suggestions = listOf(bell)))
        compose.onNode(hasText(sharedWords("lib_add")) and hasClickAction()).performClick()
        compose.waitUntil(5_000) { toasts.current?.toast?.text == sharedWords("camp_suggest_added", "Brass Bell") }
        assertEquals(emptyList<CampSuggestion>(), camp.view.value.suggestions)
    }

    @Test
    fun aPhoneWithoutTheCampShowsNoCampBarAndSaysNothingOfOne() {
        camp(member.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.OWN, suggestAnswer = CampSuggestAnswer("sg-0", added = true)))
        try {
            compose.setContent {
                Shell(1f, graph = { app -> object : UiGraph by app { override val features = app.features.copy(camp = false) } }) {
                    CampBars()
                    CampHost()
                }
            }
            compose.waitForIdle()
            assertEquals("Rejoin", 0, compose.onAllNodesWithText(sharedWords("camp_rejoin")).fetchSemanticsNodes().size)
            camp(member.copy(suggestAnswer = CampSuggestAnswer("sg-1", added = true)))
            runCatching { compose.waitUntil(5_000) { toasts.current != null } }
            assertNull(toasts.current?.toast?.text)
        } finally {
            camp(CampView())
        }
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
        compose.waitUntil(5_000) { toasts.current?.toast?.text == sharedWords("camp_suggest_yes", "Kit") }
        toasts.current?.dismiss()
        camp(member.copy(state = state.copy(seq = 2), suggestAnswer = CampSuggestAnswer("sg-1", added = true)))
        compose.waitForIdle()
        assertNull("said once", toasts.current)
        camp(member.copy(suggestAnswer = CampSuggestAnswer("sg-2", added = false)))
        compose.waitUntil(5_000) { toasts.current?.toast?.text == sharedWords("camp_suggest_no", "Kit") }
    }

    @Test
    fun aPhraseFromThePickerShowsAsYourBubbleUnderTheBandAndAHeartFloatsAndCountsForTheFirstRow() {
        // 4.5 (design 3.3 and 5.2): the cue and the reaction go through the app's Camp, which hands them back at once.
        val activity = compose.activity
        val store = Lyrify.settings(activity)
        var open by mutableStateOf(true)
        fun heartsSent() = runBlocking { store.settings.first() }.camp.reactionsSent[Messages.CAMP_HEARTS[0]] ?: 0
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
                compose.onNodeWithContentDescription(sharedWords("camp_react_more")).performClick()
                compose.waitForIdle()
                assertEquals("no heart counted before the tap", 0, heartsSent())
                // Frame by frame, so the float and the bubble are seen before they fade.
                compose.mainClock.autoAdvance = false
                compose.onNodeWithContentDescription(sharedWords(HEART_WORDS[0])).performClick()
                compose.waitUntil(5_000) {
                    compose.mainClock.advanceTimeByFrame()
                    compose.onAllNodesWithTag(CAMP_REACTION_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
                // DataStore runs the change in its caller's context, here the picker's scope on the test's clock: with no frame
                // the write never ends, and holds every later one.
                compose.waitUntil(5_000) {
                    compose.mainClock.advanceTimeByFrame()
                    heartsSent() == 1
                }
                compose.onNodeWithText(sharedWords("camp_cue_riff")).performScrollTo().performClick()
                compose.waitUntil(5_000) {
                    compose.mainClock.advanceTimeByFrame()
                    compose.onAllNodesWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
                assertEquals(listOf(CampMoment.Said(campId, "s-wren", "riff")), moments)
                // Half a second more, for a second write that comes late.
                runCatching {
                    compose.waitUntil(500) {
                        compose.mainClock.advanceTimeByFrame()
                        heartsSent() > 1
                    }
                }.onFailure { if (it !is ComposeTimeoutException) throw it }
                assertEquals("the heart counted once", 1, heartsSent())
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
            val up = sharedWords("camp_cue_up")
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
            compose.onNode(hasText(sharedWords("camp_end_all")) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                camp.view.value.phase == CampPhase.ENDED
            }
            val line = sharedWords("camp_closing_show")
            // The rest of End runs on the activity's scope, handed back through the main looper.
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.mainClock.advanceTimeByFrame()
                compose.onAllNodes(hasText(line) and SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf(CampMoment.Closed(campId, "show")), moments)
            // Each line rains its own emoji.
            assertEquals(Messages.CAMP_CLOSERS.indices.map { runBlocking { getString(CLOSING_WORDS[it]) }.substringAfterLast(' ') }, Messages.CAMP_CLOSERS.map(CLOSING_EMOJI::getValue))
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
            picksAuk()
            compose.onNode(hasText(sharedWords("camp_pass_to", "Auk")) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == sharedWords("camp_not_handed", "Auk")
            }
            assertEquals(CampPhase.HOSTING, camp.view.value.phase)
            assertEquals(emptyList<CampMoment>(), moments)
        }
    }

    @Test
    fun theEndSheetsPassTheMicWhileTheAppsCampIsEndingSaysNothing() {
        // Auk in the Camp and its End on its way: leave() refuses for the End, so nothing is handed and no toast says a word.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val auk = friend.copy(level = Messages.CAMP_LEVEL)
        inTheAppsCamp(listOf(auk)) {
            camp(hosting.copy(state = hosting.state!!.copy(ended = true)))
            joins(auk)
            passTheMicSaysNothing()
            assertEquals(CampPhase.HOSTING, camp.view.value.phase)
        }
    }

    @Test
    fun theEndSheetsPassTheMicOnceTheAppsCampHasEndedSaysNothing() {
        // The sheet still open as the Camp ended with its ENDs alone, no ended state made: nothing is handed, nothing said.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val auk = friend.copy(level = Messages.CAMP_LEVEL)
        inTheAppsCamp(listOf(auk)) {
            camp(hosting.copy(state = hosting.state!!.copy(ended = true)))
            joins(auk)
            camp(hosting.copy(phase = CampPhase.ENDED))
            passTheMicSaysNothing()
            assertEquals(CampPhase.ENDED, camp.view.value.phase)
        }
    }

    /** [who] joins the app's Camp, as invited; its ended state made first, so no state goes. */
    private fun joins(who: Friend) {
        val camp = HuddleGraph.camp(compose.activity)
        Camp::class.java.getDeclaredField("invited").apply { isAccessible = true }.set(camp, setOf(who.id))
        runBlocking { camp.received(who, Message.CampSignal("m-join", 0, campId, CampSignalType.JOIN)) }
    }

    /** Auk picked on the sheet shown, which lists them only once Huddle's state reached it. */
    private fun picksAuk() {
        val auk = hasText("Auk") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
        compose.waitUntil(10_000) { compose.onAllNodes(auk).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(auk).performScrollTo().performClick()
    }

    /** The End sheet's Pass the mic to Auk: no toast, neither handed nor kept, once the IO thread had its moment. */
    private fun passTheMicSaysNothing() {
        val activity = compose.activity
        compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.End) {} } }
        picksAuk()
        compose.onNode(hasText(sharedWords("camp_pass_to", "Auk")) and hasClickAction()).performScrollTo().performClick()
        saysNothing()
    }

    /** No toast, once the IO thread had its moment. */
    private fun saysNothing() = repeat(100) {
        Thread.sleep(5)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(toasts.current?.toast?.text)
    }

    @Test
    fun aMembersLeaveFromCampSettingsAndTheirLeaveSheetLeaveTheAppsCampWithTheirGoodbye() {
        // 4.5 (design 3.7): in a Camp with its social side, Leave the Camp opens the Leave sheet; its Leave goes with Cheers.
        // Kit's made-up keys cannot seal a LEAVE: Kit is no friend by then, so it goes nowhere.
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        var sheet by mutableStateOf<CampSheet?>(CampSheet.Settings)
        queues(songsPlaying)
        inTheAppsCamp(listOf(kit)) { moments ->
            camp(memberInControl)
            compose.setContent { Shell(1f) { CampSheetsHost(sheet) { sheet = it } } }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_control_you_others"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(sharedWords("camp_leave_camp")) and hasClickAction()).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(CampSheet.Leave, sheet) }
            val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleStorage
            runBlocking { assertTrue(storage.change { it.copy(friends = emptyList()) }) }
            compose.onNode(hasText(sharedWords("camp_bye_cheers")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo().performClick()
            compose.onNode(hasText(activity.getString(R.string.camp_leave)) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current?.toast?.text == activity.getString(R.string.camp_left)
            }
            assertEquals(CampPhase.LEFT, camp.view.value.phase)
            assertEquals(listOf(CampMoment.Left(campId, "s-wren", "cheers")), moments)
        }
    }

    @Test
    fun aMembersLeaveSheetSaysNothingOnceTheirCampHasEnded() {
        // Nothing was left (Camp.leave is false): the ended state told them already (b2 council r5, K7).
        val activity = compose.activity
        inTheAppsCamp {
            camp(member.copy(phase = CampPhase.ENDED))
            compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.Leave) {} } }
            compose.onNode(hasText(activity.getString(R.string.camp_leave)) and hasClickAction()).performScrollTo().performClick()
            saysNothing()
        }
    }

    @Test
    fun aMembersLeaveInCampSettingsSaysNothingOnceTheirCampHasEnded() {
        val activity = compose.activity
        inTheAppsCamp {
            camp(member.copy(phase = CampPhase.ENDED))
            compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.Settings) {} } }
            compose.onNode(hasText(sharedWords("camp_leave_camp")) and hasClickAction()).performScrollTo().performClick()
            saysNothing()
        }
    }

    @Test
    fun aMembersLeaveOnThePlayersCampRowSaysNothingOnceTheirCampHasEnded() {
        // The row drawn from the Camp a moment before it ended.
        val activity = compose.activity
        inTheAppsCamp {
            camp(member.copy(phase = CampPhase.ENDED))
            compose.setContent { Shell(1f) { CampRow(member, ui(own), onQueue = {}, onLibrary = {}, onMore = {}, onEnd = { error("a member has no End") }) } }
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_leave)).performClick()
            saysNothing()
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
            // Its social side shows once Huddle's friends reached the row.
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription(sharedWords("camp_suggest_song"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(activity.getString(R.string.camp_leave)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(sharedWords("camp_say_goodbye")).assertExists()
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
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_drink")) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(sharedWords("camp_drink")) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(sharedWords("camp_drink_back")) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText("Wren") and hasText("${activity.getString(R.string.camp_you)} · ${sharedWords("camp_drink")}")).assertExists()
            assertEquals(listOf(CampMoment.Break(campId, "s-wren")), moments)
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
            compose.runOnIdle { playCards(AndroidUiGraph(activity, activity.resources, toasts), activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
            picksAuk()
            compose.onNode(hasText(sharedWords("camp_add")) and hasClickAction()).performScrollTo().performClick()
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
            // Huddle's friends reach the row after its first frame.
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription(sharedWords("camp_suggest_song"))).fetchSemanticsNodes().size == 1 }
            val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleStorage
            runBlocking { assertTrue(storage.change { it.copy(friends = listOf(kit.copy(level = Messages.CAMP_LEVEL))) }) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription(sharedWords("camp_suggest_song"))).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithContentDescription(activity.getString(R.string.nav_library)).assertExists()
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
            for (words in listOf(sharedWords("camp_suggest_sent", "Kit"), sharedWords("camp_suggest_wait"))) {
                compose.runOnIdle { playCards(AndroidUiGraph(activity, activity.resources, toasts), activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
                shows(hasText(sharedWords("camp_suggest")) and hasClickAction())
                compose.onNode(hasText(sharedWords("camp_suggest")) and hasClickAction()).performScrollTo().performClick()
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
            compose.runOnIdle { playCards(AndroidUiGraph(activity, activity.resources, toasts), activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
            shows(hasText(sharedWords("camp_suggest")) and hasClickAction())
            compose.onNode(hasText(sharedWords("camp_suggest")) and hasClickAction()).performScrollTo().performClick()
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
            val skip = sharedWords("camp_cue_skip")
            shows(hasText(skip))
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
            val you = sharedWords("camp_you_in_list")
            shows(hasText("· " + activity.getString(R.string.camp_added_by, "Kit") + " · " + sharedWords("camp_queue_for", you)), unmerged = true)
            compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by, "Kit") + " · " + sharedWords("camp_queue_for", you), useUnmergedTree = true).assertExists()
            compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by_you) + " · " + sharedWords("camp_queue_for", "Auk"), useUnmergedTree = true).assertExists()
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
            camp(CampView(CampPhase.HOSTING, campId, null, "Wren", line.at(serverNow, state).wire(null)))
            runBlocking { camp.putLine(line, emptyMap()) }
            compose.setContent { Shell(1f) { CampQueue(onClose = {}) } }
            val you = sharedWords("camp_you_in_list")
            shows(hasText("· " + activity.getString(R.string.camp_added_by_you) + " · " + sharedWords("camp_queue_for", "Auk")), unmerged = true)
            compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by_you) + " · " + sharedWords("camp_queue_for", "Auk"), useUnmergedTree = true).assertExists()
            compose.onNodeWithText("· " + activity.getString(R.string.camp_added_by, "Auk") + " · " + sharedWords("camp_queue_for", you), useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun thePlayerSaysWhoTheSongPlayingIsForAsTheAppsCampTellsIt() {
        // 4.5 (design 3.2): under the artist, in a Camp only.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        val forYou = sharedWords("camp_dedicates_you", "Kit")
        inTheAppsCamp(listOf(kit)) {
            player()
            camp(member.copy(state = state.copy(playing = false, by = "s-kit", dedication = CampDedication("s-wren"), members = state.members + CampMember("Wren", CampMemberState.LISTENING, "s-wren"))))
            shows(hasText(forYou))
            compose.onNodeWithText(forYou).assertExists()
            camp(CampView())
            compose.onNodeWithText(forYou).assertDoesNotExist()
        }
    }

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
        compose.onNodeWithText(sharedWords("camp_plays_on")).assertExists()
        compose.onNodeWithText(sharedWords("camp_recap_ready")).assertExists()
        compose.onNode(hasText(sharedWords("camp_see_recap")) and hasClickAction()).performClick()
        compose.onNode(hasText(sharedWords("recap_see_insights")) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(1 to 1, opened to insights) }
        // Side by side, or the second under the first where they do not fit (the mockup's wrap): each whole on one line.
        for (scale in listOf(1f, 1.5f)) {
            fontScale = scale
            compose.waitForIdle()
            for (words in listOf(sharedWords("camp_see_recap"), sharedWords("recap_see_insights"))) {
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
        compose.onNodeWithText(sharedWords("camp_plays_on")).assertDoesNotExist()
        // Section 10's words.
        assertEquals("The song plays on, just for you", sharedWords("camp_plays_on"))
        assertEquals("Your recap is ready. Everything else from the Camp is deleted.", sharedWords("camp_recap_ready"))
        assertEquals("See the recap", sharedWords("camp_see_recap"))
    }

    @Test
    fun theHuddlePagesCampCardShowsTheCampEndedCardOverStartACampWhileTheLastCampsRecapIsHere() {
        // 4.5 (design 3.8): CampLog.recapOf of the Camp this phone was in last, ended or left.
        val activity = compose.activity
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit("camp-ended", now - 600_000, hosted = false, endedAt = now, lastSeen = now)) })
        fun shows(words: String) = compose.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty()
        var start by mutableStateOf(true)
        queues(QueueBook())
        camp(CampView(CampPhase.ENDED, "camp-ended", "f-kit", "Kit"))
        compose.setContent { Shell(1f) { CampCardHost(Modifier, start = start) } }
        compose.waitUntil(10_000) { shows("CAMP ENDED") }
        assertTrue(shows(sharedWords("camp_recap_ready")))
        assertFalse("nothing is loaded to play on", shows(sharedWords("camp_plays_on")))
        queues(songsPlaying)
        compose.waitUntil("a song is loaded, and plays on", 10_000) { shows(sharedWords("camp_plays_on")) }
        compose.onNodeWithText(sharedWords("camp_card_text")).assertExists()
        camp(CampView(CampPhase.LEFT, "camp-ended", "f-kit", "Kit"))
        compose.waitUntil(10_000) { shows("YOU LEFT THE CAMP") }
        assertFalse(shows("Auk has the mic 🎤"))
        // The mic passed as this phone left: the card for that Camp says who has it.
        camp(CampView(CampPhase.LEFT, "camp-ended", "f-kit", "Kit", micTo = "Auk"))
        compose.waitUntil(10_000) { shows("Auk has the mic 🎤") }
        assertFalse(shows(sharedWords("camp_plays_on")))
        // A Camp with no recap here shows none, nor does Library's card.
        camp(CampView(CampPhase.ENDED, "camp-unknown", "f-kit", "Kit"))
        compose.waitUntil(10_000) { !shows("CAMP ENDED") }
        compose.onNodeWithText(sharedWords("camp_card_text")).assertExists()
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
        compose.onNode(hasText(sharedWords("camp_see_recap")) and hasClickAction()).performClick()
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
        compose.onNode(hasText(sharedWords("recap_see_insights")) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(Page.CampRecaps, nav.state.pages.last()) }
    }

    @Test
    fun aMembersCampEndedOutOfThePlayerSaysSoWithSeeTheRecapAndInThePlayerAsBefore() {
        // 4.5 (design 3.8): "The Camp ended." with See the recap while its recap is here; in the player, who ended it.
        val activity = compose.activity
        queues(songsPlaying)
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit(campId, now - 600_000, hosted = false, endedAt = null, lastSeen = now)) })
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        camp(member)
        camp(member.copy(phase = CampPhase.ENDED))
        compose.waitUntil(10_000) { toasts.current?.toast == Toast(sharedWords("camp_ended_recap"), R.drawable.ic_local_fire_department, action = sharedWords("camp_see_recap")) }
        toasts.current?.dismiss(acted = true)
        compose.waitUntil(10_000) { nav.state.views == listOf(FullScreen.CampRecap(campId)) }
        compose.runOnUiThread { nav.close(FullScreen.CampRecap(campId)) }
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        camp(member)
        camp(member.copy(phase = CampPhase.ENDED))
        compose.waitUntil(10_000) { toasts.current?.toast?.text == sharedWords("camp_ended_by", "Kit") }
        // In the player its recap opens over it, once the closing line has had its time.
        compose.waitUntil(10_000) { nav.state.views == listOf(FullScreen.Player, FullScreen.CampRecap(campId)) }
    }

    @Test
    fun aJoinLetGoOpensNoRecapOfAnEarlierStay() {
        val activity = compose.activity
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit(campId, now - 600_000, hosted = false, endedAt = null, lastSeen = now)) })
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        camp(member.copy(phase = CampPhase.JOINING, state = null))
        camp(member.copy(phase = CampPhase.LEFT, state = null))
        // As long as a recap may take to open ([aCampEndedOrLeftInThePlayerOpensItsRecapOverIt]).
        runCatching { compose.waitUntil(10_000) { nav.state.views.size > 1 } }
        compose.runOnIdle { assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views) }
    }

    @Test
    fun aCampEndedOrLeftInThePlayerOpensItsRecapOverIt() {
        // 4.5 (design 3.8): every phone gets its own recap as the Camp ends for it, the host's and one who left too.
        val activity = compose.activity
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit(campId, now - 600_000, hosted = true, endedAt = null, lastSeen = now)) })
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        compose.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        camp(hosting)
        camp(hosting.copy(phase = CampPhase.ENDED))
        compose.waitUntil(10_000) { nav.state.views == listOf(FullScreen.Player, FullScreen.CampRecap(campId)) }
        compose.runOnUiThread { nav.close(FullScreen.CampRecap(campId)) }
        camp(member)
        camp(member.copy(phase = CampPhase.LEFT))
        compose.waitUntil(10_000) { nav.state.views == listOf(FullScreen.Player, FullScreen.CampRecap(campId)) }
        // Out of the player, a host's End and a Leave say so themselves (their sheets' toasts): no recap opens.
        compose.runOnUiThread { nav.close(FullScreen.CampRecap(campId)) }
        compose.runOnUiThread { nav.close(FullScreen.Player) }
        camp(hosting)
        camp(hosting.copy(phase = CampPhase.ENDED))
        compose.waitForIdle()
        Thread.sleep(3_500)
        compose.runOnIdle { assertEquals(emptyList<FullScreen>(), nav.state.views) }
    }

    /** The app with its settings read only as [read] tells them. */
    private fun reading(read: Flow<Settings>): (UiGraph) -> UiGraph = { app -> object : UiGraph by app { override val settings = object : SettingsStore by app.settings { override val settings = read } } }

    /**
     * The app's Camp header, hosting, Huddle's state on it only as [read] tells it, the settings read at once. [test] gets
     * each note the header sets, as it is set: a bubble's words are in no semantics, and of two at once only the last shows.
     */
    private fun headerReading(read: Flow<HuddleState>, graph: (UiGraph) -> UiGraph = reading(flowOf(Settings())), test: (List<CampNote>) -> Unit) = inTheAppsCamp {
        val huddle = HuddleGraph.huddle(compose.activity)
        val state = Huddle::class.java.getDeclaredField("state").apply { isAccessible = true }
        val real = state.get(huddle)
        state.set(huddle, read)
        try {
            readingNotes { notes, _ ->
                camp(hosting)
                compose.setContent { Shell(1f, graph) { CampHeader(rememberCampView(), onClose = {}, onSettings = {}, onMembers = {}) } }
                compose.waitForIdle()
                test(notes)
            }
        } finally {
            state.set(huddle, real)
        }
    }

    /** [test] with each note the header sets, in their order, and each it takes down with none in its place. */
    private fun readingNotes(test: (notes: List<CampNote>, down: List<CampNote>) -> Unit) {
        val notes = CopyOnWriteArrayList<CampNote>()
        val down = CopyOnWriteArrayList<CampNote>()
        var header: Any? = null
        val watching = Snapshot.registerGlobalWriteObserver { set ->
            val note = ((set as? State<*>)?.value as? IndexedValue<*>)?.value as? CampNote
            if (note != null) {
                header = set
                notes += note
            } else if (set === header) {
                down += notes.last()
            }
        }
        try {
            test(notes, down)
        } finally {
            watching.dispose()
        }
    }

    /** [moment], then a drink for Auk, waited for: the header takes them one by one, so by then it is done with [moment]. */
    private fun saidAndTaken(moment: CampMoment, notes: List<CampNote>) {
        val before = notes.size
        said(moment)
        said(CampMoment.Break(campId, "s-auk"))
        compose.waitUntil(10_000) {
            compose.mainClock.advanceTimeByFrame()
            notes.drop(before).any { it.words == sharedWords("camp_drink_said", "Auk") }
        }
    }

    @Test
    fun momentsThatComeBeforeHuddleIsReadAreSaidOnceItIsInTheirOrderEachOnce() {
        // Judged before, the phrase and the dedication to Wren are from and to nobody this phone knows: no bubble at all.
        val read = MutableSharedFlow<HuddleState>(replay = 1)
        fun bubbles() = compose.onAllNodesWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().size
        headerReading(read) { notes ->
            said(CampMoment.Said(campId, "s-wren", "riff"))
            said(CampMoment.Dedicated(campId, "s-auk", "s-wren", null, "h-lantern"))
            compose.waitForIdle()
            assertEquals(0, bubbles())
            assertTrue(read.tryEmit(HuddleState(name = "Wren", self = "s-wren")))
            // The last said is the one that stays.
            compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(sharedWords("camp_dedicates_you", "Auk")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(sharedWords("camp_thanks")) and hasClickAction()).assertExists()
            compose.mainClock.advanceTimeBy(10_000)
            compose.waitForIdle()
            assertEquals(0, bubbles())
            assertEquals(listOf(sharedWords("camp_cue_riff"), sharedWords("camp_dedicates_you", "Auk")), notes.map { it.words })
        }
    }

    @Test
    fun whatAMemberListedAsNoOneSaysIsNeverYoursOnAMembersPhoneNorSaidOnTheHosts() {
        val camp = HuddleGraph.camp(compose.activity)
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        val auk = Friend("f-auk", "Auk", "o-auk", "i-auk", "ok", "ik", "j-auk", addedAt = 1, self = "s-auk", level = Messages.SOCIAL_LEVEL)
        fun cues(self: String?, vararg codes: String) = codes.mapIndexed { at, code -> CampCue("$self-$code", code, camp.serverNow()!! - 100 + at, self) }
        headerReading(flowOf(HuddleState(name = "Wren", self = "s-wren", friends = listOf(kit, auk)))) { notes ->
            // What the header says up to Auk's phrase, the last of each phone's.
            fun heard(from: Int): List<Pair<String, String?>> {
                compose.waitUntil(5_000) { notes.drop(from).lastOrNull()?.words == sharedWords("camp_cue_solo") }
                return notes.drop(from).map { it.words to it.face?.name }
            }
            // Wren in Kit's Camp, whose host is on 4.6.0 and passes on what names no one.
            camp(member)
            runBlocking { camp.received(kit, state.copy(seq = 2, cues = cues(null, "drink", "back", "cheers", "thanks", "riff") + cues("s-auk", "solo").map { it.copy(at = it.at + 50) })) }
            val asMember = heard(0)
            // Wren hosts Auk and Kit, whose KJB says it is Wren.
            camp(hosting)
            Camp::class.java.getDeclaredField("invited").apply { isAccessible = true }.set(camp, setOf("f-kit", "f-auk"))
            runBlocking {
                for (friend in listOf(auk, kit.copy(self = "s-wren"))) camp.received(friend, Message.CampSignal("join-${friend.id}", 0, campId, CampSignalType.JOIN))
                camp.received(kit.copy(self = "s-wren"), Message.CampReact("r-kit", 0, campId, emptyList(), cues("kit", "drink", "back", "cheers", "thanks", "riff")))
                camp.received(auk, Message.CampReact("r-auk", 0, campId, emptyList(), cues("auk", "solo")))
            }
            val auks = sharedWords("camp_cue_solo") to "Auk"
            assertEquals("a member's phone, the host's", listOf(sharedWords("camp_cue_riff") to null, auks) to listOf(auks), asMember to heard(asMember.size))
        }
    }

    @Test
    fun aRudePhraseThatComesBeforeCleanWordsIsReadWaitsForIt() {
        val read = MutableSharedFlow<Settings>(replay = 1)
        fun bubbles() = compose.onAllNodesWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().size
        headerReading(flowOf(HuddleState(name = "Wren", self = "s-wren")), reading(read)) { notes ->
            said(CampMoment.Said(campId, "s-auk", "shit"))
            compose.waitForIdle()
            assertEquals(0, bubbles())
            assertTrue(read.tryEmit(Settings(camp = CampSettings(cleanWords = true))))
            compose.waitUntil(5_000) { bubbles() == 1 }
            assertEquals(listOf(sharedWords("camp_cue_whoa")), notes.map { it.words })
        }
    }

    @Test
    fun aMomentIsSaidWhenHuddlesFileCannotBeReadToo() {
        // The state is then an empty stand-in, equal to the one the header draws before it reads any; here it comes after
        // the settings, so nothing but its coming can start the wait's end.
        val read = MutableSharedFlow<HuddleState>(replay = 1)
        headerReading(read) {
            said(CampMoment.Joined(campId, "s-auk"))
            compose.waitForIdle()
            assertEquals(0, compose.onAllNodesWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().size)
            assertTrue(read.tryEmit(HuddleState()))
            compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Auk's in 🤘"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test
    fun aJoinInACampWithoutItsSocialSideShowsItsBubbleWithNoSayHi() {
        // 4.5 (design 2.1): Kit is on 4.4, so Wren's hello would go nowhere; the join still shows.
        val activity = compose.activity
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.CAMP_LEVEL)
        inTheAppsCamp(listOf(kit)) {
            camp(memberInControl)
            compose.setContent { Shell(1f) { CampHeader(rememberCampView(), onClose = {}, onSettings = {}, onMembers = {}) } }
            // With no friends read yet there is no Say Hi either.
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription(sharedWords("camp_control_you_others"))).fetchSemanticsNodes().isNotEmpty() }
            said(CampMoment.Joined(campId, "s-auk"))
            compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Auk's in 🤘"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(sharedWords("camp_say_hi")), useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun aGoodbyeAndAPassedMicSayTheirByeWordsInTheRealHeader() {
        // The header reads the goodbye words (BYE_WORDS) in composition and its notes take them as read (U2d0b-2).
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.SOCIAL_LEVEL)
        inTheAppsCamp(listOf(kit)) {
            camp(member)
            compose.setContent { Shell(1f) { CampHeader(rememberCampView(), onClose = {}, onSettings = {}, onMembers = {}) } }
            said(CampMoment.Left(campId, "s-auk", "peace"))
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Auk left: Peace out ✌️"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            compose.onNode(hasContentDescription("Auk left: Peace out ✌️"), useUnmergedTree = true).assertExists()
            said(CampMoment.NewHost(campId, "s-auk", "night"))
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Passing the mic to Auk 🎤 Auk hosts now · Goodnight, rockers 🌙"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            compose.onNode(hasContentDescription("Passing the mic to Auk 🎤 Auk hosts now · Goodnight, rockers 🌙"), useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun aMembersHeaderAndCampSettingsSayTheHostChangesSongs() {
        // campControlWords gives a shared string the header's pill and Camp settings read (U2d0b-2).
        inTheAppsCamp {
            camp(member)
            var sheet by mutableStateOf(false)
            compose.setContent { Shell(1f) { if (sheet) CampSheetsHost(CampSheet.Settings) {} else CampHeader(rememberCampView(), onClose = {}, onSettings = {}, onMembers = {}) } }
            compose.onNode(hasContentDescription("Only the host can change songs"), useUnmergedTree = true).assertExists()
            sheet = true
            compose.waitForIdle()
            compose.onNodeWithText("Only the host can change songs", useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun theHostsPickSheetForMoreSongsThanTheCampTakesSaysTheMostAtOnce() {
        val activity = compose.activity
        // A play asks the session's controller: here the service binds to nothing (ReorderHandleTest).
        shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        val cards = listOf(ReadCard("c1", "f-kit", opened = false, songs = (1..11).map { song("Music/Made up/Moss $it.mp3") }))
        inTheAppsCamp {
            camp(hosting)
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            compose.runOnIdle { playCards(AndroidUiGraph(activity, activity.resources, toasts), activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.getString(R.string.remove_cancel))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Up to 10 songs at a time", useUnmergedTree = true).assertExists()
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
                said(CampMoment.Dedicated(campId, "s-auk", "s-wren", null, "h-lantern"))
                val thanks = hasText(sharedWords("camp_thanks")) and hasClickAction()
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
            val forYou = sharedWords("camp_dedicates_you", "Kit")
            val forAuk = sharedWords("camp_dedicated", "Auk", activity.getString(R.string.camp_you))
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
            camp(hosting)
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            compose.runOnIdle { playCards(AndroidUiGraph(activity, activity.resources, toasts), activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
            // Offered first, so Huddle's state is on the sheet: before it is, no sheet offers one.
            val dedicate = hasText(sharedWords("camp_dedicate_to"))
            shows(dedicate)
            camp(hosting.copy(state = state.copy(next = listOf(waiting))))
            compose.waitUntil(10_000) { compose.onAllNodes(dedicate).fetchSemanticsNodes().isEmpty() }
            compose.onNode(hasText(sharedWords("camp_add")) and hasClickAction()).performScrollTo().performClick()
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
                compose.runOnIdle { playCards(AndroidUiGraph(activity, activity.resources, toasts), activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-kit" to "Kit"), "Huddle"), shuffle = false) }
                picksAuk()
                compose.onNode(hasText(sharedWords("camp_add")) and hasClickAction()).performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    toasts.current != null
                }
                toasts.current?.toast?.text
            }
            assertEquals(listOf(sharedWords("camp_added", "Brass-Bell.mp3"), sharedWords("camp_dedicate_one", "Brass-Bell.mp3")), said)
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
        val add = compose.onNode(hasText(sharedWords("lib_add")) and hasClickAction())
        // Both taps before the next frame: a touch moves the test clock on, a click action does not.
        val click = add.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread {
            click()
            click()
        }
        compose.waitUntil(5_000) { camp.view.value.suggestions.size < 2 }
        compose.waitForIdle()
        assertEquals(listOf(tide), camp.view.value.suggestions)
        compose.onNodeWithText(sharedWords("camp_suggests", "Kit", "Tide Bell")).assertExists()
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
            val skip = sharedWords("camp_cue_skip")
            shows(hasText(skip))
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
            val skip = sharedWords("camp_cue_skip")
            shows(hasText(skip))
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
            val skip = sharedWords("camp_cue_skip")
            shows(hasText(skip))
            runBlocking { lock.lock() }
            try {
                compose.onNodeWithText(skip).performScrollTo().performClick()
                compose.onNodeWithText(skip).performScrollTo().assertIsNotEnabled()
                restoration.emulateSavedInstanceStateRestore()
                shows(hasText(skip))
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
        queues(songsPlaying)
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(activity).keepCamp(CampVisit(campId, now - 600_000, hosted = false, endedAt = null, lastSeen = now)) })
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell(1f) { CompositionLocalProvider(LocalNavigator provides nav) { CampHost() } } }
        camp(member)
        camp(member.copy(phase = CampPhase.ENDED))
        compose.waitUntil(10_000) { toasts.current?.toast?.text == sharedWords("camp_ended_by", "Kit") }
        val ended = toasts.current
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(10_000) { FullScreen.CampRecap(campId) in nav.state.views }
        assertEquals(listOf(FullScreen.Player, FullScreen.CampRecap(campId)), nav.state.views)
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
        queues(songsPlaying)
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
        assertEquals(sharedWords("camp_ended_by", "Kit"), toasts.current?.toast?.text)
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
        queues(songsPlaying)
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
        assertEquals(sharedWords("camp_ended_by", "Kit"), toasts.current?.toast?.text)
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
        queues(songsPlaying)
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
        assertEquals(sharedWords("camp_ended_by", "Kit"), toasts.current?.toast?.text)
        compose.runOnUiThread { nav.close(FullScreen.Player) }
        walk(3_000)
        assertEquals(sharedWords("camp_ended_recap"), toasts.current?.toast?.text)
        assertEquals(sharedWords("camp_see_recap"), toasts.current?.toast?.action)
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
            assertEquals(sharedWords("camp_ended_recap"), offered?.toast?.text)
            assertEquals(sharedWords("camp_see_recap"), offered?.toast?.action)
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
            val skip = sharedWords("camp_cue_skip")
            shows(hasText(skip))
            compose.onNodeWithText(skip).performScrollTo().performClick()
            compose.waitUntil(10_000) { sentTo(kit).any { it is Message.CampSignal && it.type == CampSignalType.ASK_SKIP } }
            compose.waitForIdle()
            restoration.emulateSavedInstanceStateRestore()
            shows(hasText(skip))
            compose.onNodeWithText(skip).performScrollTo().assertIsNotEnabled()
        }
    }

    /**
     * [test] in the app's Camp with its social side at hand: this phone is Wren (s-wren) with [friends], and the server's
     * clock is known, so a cue, a reaction or an End goes as on a phone; [test] hears each moment the Camp says. What
     * Huddle sends lands in [sent], never on the network: a friend's message goes once their key is readable; made-up
     * keys seal nothing, as before; the server's [answer] to each. Wren's Huddle, its server, the clock and the Camp's own social state (a drink, the cues'
     * limits) are as before after it.
     */
    private fun inTheAppsCamp(friends: List<Friend> = emptyList(), answer: PostAnswer = PostAnswer.POSTED, test: (moments: List<CampMoment>) -> Unit) {
        val activity = compose.activity
        val camp = HuddleGraph.camp(activity)
        val huddle = HuddleGraph.huddle(activity)
        val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(huddle) as HuddleStorage
        val server = Huddle::class.java.getDeclaredField("server").apply { isAccessible = true }
        val real = server.get(huddle) as HuddleServer
        val before = runBlocking { storage.state.first() }
        val clock = clock(camp)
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
            compose.waitForIdleAnyTime()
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

    private val inPlayer get() = hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, sharedWords("player_pane")))

    /** Kit as a friend whose mailbox opens here ([sentTo]), on a KJB a Camp takes. */
    private val campKit = friend.copy(id = "f-kit", name = "Kit", self = "s-kit", outKey = HuddleCrypto.encode(ByteArray(HuddleCrypto.KEY_BYTES)), level = Messages.CAMP_LEVEL)

    /** The server tells its clock no more, in [inACampWithKit]. */
    @Volatile private var clockSilent = false

    /**
     * [test] in the app's Camp with Kit a friend, over [book] as this phone's queues, with no live link, so nothing goes on
     * the network; [player] is the player's part the Camp asks. A Camp still on is left, or ended, after it.
     */
    private fun inACampWithKit(book: QueueBook, player: CampPlayer, kit: Friend = campKit, test: (camp: Camp) -> Unit) {
        val camp = HuddleGraph.camp(compose.activity)
        val link = Camp::class.java.getDeclaredField("link").apply { isAccessible = true }
        val real = link.get(camp) as CampLink
        // The app's one Camp asks the server's clock so many times in 10 minutes, and the phone's clock stands still here: each
        // test has them all again, on a server's clock that stands with it, so its samples agree.
        val room = Camp::class.java.getDeclaredField("clockRoom").apply { isAccessible = true }.get(camp)
        room.javaClass.getDeclaredField("left").apply { isAccessible = true }.setDouble(room, 40.0)
        val ahead = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        queues(book)
        inTheAppsCamp(listOf(kit)) {
            link.set(camp, object : CampLink by real {
                override fun hold(): Job = Job()

                override suspend fun serverClock(): ClockSample? {
                    if (clockSilent) return null
                    val sent = SystemClock.elapsedRealtimeNanos()
                    return ClockSample(sent, sent / 1e6 + ahead, sent + 1_000_000)
                }

                override suspend fun sync(): Boolean = false
            })
            camp.attach(player)
            try {
                test(camp)
            } finally {
                runBlocking { withTimeout(30.seconds) { camp.leave() } }
                link.set(camp, real)
            }
        }
    }

    /**
     * One turn of the app's own follower ([turns]) over this phone's queue as it is, with no music for a filler; what it
     * tells the Camp is told, as the player's part does.
     */
    private fun follows(camp: Camp, turns: CampTurns) {
        val queue = PlayerGraph.core(compose.activity).book.value.current
        val moves = turns.turn(
            camp.view.value,
            camp.serverNow(),
            lateMs = 0,
            now = CampPlayerNow(
                playWhenReady = true, pausedFor = PausedBy.USER, waitPause = false, suppressed = false, playing = queue != null, buffering = false, positionMs = 0, speed = 1f, durationMs = 0,
                ended = false, queue = queue, uid = queue?.items?.getOrNull(queue.index)?.uid, nextUid = null, gain = 1f, dipping = false, holding = false,
            ),
        )
        turns.applied(playWhenReady = true)
        if (CampCall.STEP_OUT_OWN in moves.calls) runBlocking { camp.stepOut(StepOut.OWN) }
        camp.filling(moves.step?.filling == true)
        compose.waitForIdleAnyTime()
    }

    private fun clock(camp: Camp) = Camp::class.java.getDeclaredField("clock").apply { isAccessible = true }.get(camp) as CampClock

    private fun turns(camp: Camp) = CampTurns(CampFollower { System.nanoTime() }, camp.files, { _, _, _, _ -> null }, wanted = true)

    /** What the player was asked in [joinedWithNothingLoaded]. */
    private val asked = CopyOnWriteArrayList<String>()

    /** Where the player's buttons go in [joinedWithNothingLoaded], for what a greyed one never sends. */
    private var steer: ((CampAction, Long?) -> Unit)? = null

    /**
     * Kit's Camp joined by its card on a phone with nothing loaded, as one that has never played, and [test] in the player
     * that opened, once Kit's first state is heard: Kit sends songs or not ([sends]), [control]s them or lets everyone, and
     * the song is not here, nor any other to play for it. A turn of the follower goes with `follows`. With [slides] the
     * player is still drawn once closed, as while it slides away; with [told] the app says what the Camp tells it, with no
     * recap kept. [kit] is Kit as a friend; [joining] looks at the player before Kit's first state, and with [heard] false
     * none comes: [test] goes on while this phone joins.
     */
    private fun joinedWithNothingLoaded(sends: Boolean, control: CampControl = CampControl.HOST, slides: Boolean = false, told: Boolean = false, kit: Friend = campKit, joining: () -> Unit = {}, heard: Boolean = true, test: (camp: Camp, nav: Navigator, follows: () -> Unit) -> Unit) {
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        val part = object : CampPlayer by NotedPlayer() {
            // The library is read, and has neither the song nor another version of it.
            override suspend fun copy(song: CardSong, hash: String): CampCopy = CampCopy()
        }
        inACampWithKit(QueueBook(), part, kit) { camp ->
            val turns = turns(camp)
            camp(CampView(invites = listOf(CampInvite(CAMP_ID, kit.id, kit.name, lantern, System.currentTimeMillis(), CampJoin.FREE))))
            val graph = { app: UiGraph ->
                object : UiGraph by app {
                    // The toast that offers a recap has the words of a host's end with nothing loaded, and would pass for it.
                    override val campLog = if (!told) app.campLog else object : CampLog by app.campLog {
                        override suspend fun recapOf(campId: String): CampRecap? = null
                    }
                    override val player = object : PlayerUiPort by app.player {
                        override fun playPause() {
                            asked += "play"
                        }

                        override fun previous() {
                            asked += "previous"
                        }

                        override fun next() {
                            asked += "next"
                        }

                        override fun seekBy(deltaMs: Long) {
                            asked += "seek"
                        }
                    }
                }
            }
            compose.setContent {
                Shell(1f, graph) {
                    CompositionLocalProvider(LocalNavigator provides nav) {
                        CampCardHost(Modifier)
                        if (told) CampHost()
                        steer = rememberCampSteer(rememberCampView(), ui = null) {}
                        val open = FullScreen.Player in nav.state.views
                        val opened = remember { Kept(false) }
                        if (open) opened.value = true
                        if (open || slides && opened.value) PlayerView(Settings())
                    }
                }
            }
            val join = hasText(sharedWords("camp_join")) and hasClickAction()
            shows(join)
            compose.onNode(join).performClick()
            val header = hasText(sharedWords("camp_with", "Kit")) and inPlayer
            runCatching { shows(header, unmerged = true) }
            assertEquals("Joining, the player: ${camp.view.value.phase}", listOf<FullScreen>(FullScreen.Player), nav.state.views)
            compose.onNode(header, useUnmergedTree = true).assertExists()
            // Kit's state makes a listener of this phone as it is heard, on this thread: with fewer samples the clock's own thread
            // does it later, and the test could go on before the screen draws it.
            compose.waitUntil("the server's clock is settled", 10_000) { clock(camp).settled }
            joining()
            if (!heard) return@inACampWithKit test(camp, nav) { follows(camp, turns) }
            val kits = state.copy(
                campId = CAMP_ID, serverMs = camp.serverNow()!!, autoSend = sends, control = control,
                members = state.members + CampMember("Wren", CampMemberState.LISTENING, "s-wren"), next = listOf(CampSong(bell, "h-bell")),
            )
            runBlocking { camp.received(kit, kits) }
            compose.waitUntil("Kit's state is heard, and its song looked for here", 10_000) { camp.view.value.phase == CampPhase.LISTENING && "h-lantern" in camp.view.value.lookedUp }
            follows(camp, turns)
            assertTrue("the follower has nothing to play for Kit's song", camp.view.value.filling)
            test(camp, nav) { follows(camp, turns) }
        }
    }

    private val bell = CardSong("Brass Bell", "Rook Ellery", null, 190_000)

    /** The player's button named [label]. */
    private fun button(label: String) = compose.onNode(hasContentDescription(label) and inPlayer)

    /** The heart and More are greyed and both say [words]. */
    private fun heartAndMoreSay(words: String) {
        val greyed = compose.onAllNodes(hasContentDescription(words) and inPlayer)
        greyed.assertCountEquals(2)
        for (at in 0..1) greyed[at].assertIsNotEnabled()
    }

    /** The player, opened or open, closes itself: drawn between the looks, as one never drawn has nothing to close it. */
    private fun closes(nav: Navigator, why: String) {
        runCatching {
            compose.waitUntil(why, 10_000) {
                compose.waitForIdle()
                nav.state.views.isEmpty()
            }
        }
        assertEquals(why, emptyList<FullScreen>(), nav.state.views)
    }

    @Test
    fun joinedOnAPhoneThatHasNeverPlayedThePlayerSaysWhichSongComesWithLeaveAtHand() = joinedWithNothingLoaded(sends = true) { camp, nav, _ ->
        compose.onNode(hasText(sharedWords("camp_getting", lantern.title, "Kit")) and inPlayer, useUnmergedTree = true).assertExists()
        compose.onNode(hasText(sharedWords("camp_sync_getting", "Kit")) and inPlayer, useUnmergedTree = true).assertExists()
        val activity = compose.activity
        // Greyed, a tap on each does nothing; a seek button offers TalkBack none either.
        val seeks = listOf(sharedPlural("player_back_seconds", 30, "30"), sharedPlural("player_forward_seconds", 10, "10"))
        for (label in seeks + activity.getString(R.string.player_play)) button(label).assertIsNotEnabled().performTouchInput { click() }
        compose.waitForIdleAnyTime()
        compose.runOnIdle { assertEquals(emptyList<String>(), asked) }
        // A seek goes to the Camp here, which would say that Kit controls.
        assertNull("a greyed seek says nothing", toasts.current?.toast?.text)
        for (label in seeks) button(label).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        // The heart and More name no song's action: there is none.
        heartAndMoreSay(sharedWords("camp_wait_download"))
        compose.onNode(hasContentDescription(activity.getString(R.string.lib_favourite_song)) and inPlayer).assertDoesNotExist()
        button(sharedWords("player_queue")).assertIsEnabled()
        // Only Kit controls: Previous says so, and Next asks them, which needs no song here.
        button(activity.getString(R.string.player_previous)).assertIsEnabled().performClick()
        says(sharedWords("camp_host_controls", "Kit"))
        compose.runOnUiThread { toasts.current?.dismiss() }
        button(activity.getString(R.string.player_next)).assertIsEnabled().performClick()
        shows(hasText(sharedWords("camp_ask_skip")))
        // There is no next song to play just for them.
        compose.onNodeWithText(sharedWords("camp_own")).assertDoesNotExist()
        compose.onNodeWithText(sharedWords("camp_controls_text", "Kit", lantern.title)).assertDoesNotExist()
        val cancel = hasText(sharedWords("remove_cancel")) and hasClickAction()
        compose.onNode(cancel).performClick()
        compose.waitUntil("the ask is closed", 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodes(cancel).fetchSemanticsNodes().isEmpty()
        }
        button(sharedWords("camp_leave")).performClick()
        // Leave goes on through the main looper, which a wait on no node does not run.
        compose.waitUntil("the Camp is left", 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            camp.view.value.phase == CampPhase.LEFT
        }
        says(sharedWords("camp_left_card"))
        closes(nav, "the Camp left, the player")
    }

    @Test
    fun whileJoiningPreviousAndNextAreOffAndTheHeartAndMorePromiseNothing() {
        val steps = listOf(R.string.player_previous, R.string.player_next)
        fun joining() {
            for (label in steps + R.string.lib_favourite_song) button(compose.activity.getString(label)).assertIsNotEnabled()
            button(sharedWords("player_more")).assertIsNotEnabled()
            compose.onAllNodes(hasContentDescription(sharedWords("camp_wait_download"))).assertCountEquals(0)
        }
        joinedWithNothingLoaded(sends = true, joining = ::joining) { camp, _, _ ->
            for (label in steps) button(compose.activity.getString(label)).assertIsEnabled()
            // Kit's state can be here before the server's clock is: joining still. A clock read here would end that at its next sample.
            clockSilent = true
            clock(camp).clear()
            camp(camp.view.value.copy(phase = CampPhase.JOINING))
            joining()
            // Nor does your row in Who's in the Camp.
            seesMembers()
            yourRowSays(compose.activity.getString(R.string.camp_you))
        }
    }

    /** Who's in the Camp, opened from the player's faces. */
    private fun seesMembers() {
        compose.onNode(SemanticsMatcher("opens who is in the Camp") { it.config.getOrNull(SemanticsActions.OnClick)?.label == sharedWords("camp_members_see") } and inPlayer).performClick()
        shows(hasText(sharedWords("camp_members")))
    }

    private fun yourRowSays(words: String) = compose.onNode(hasText("Wren") and hasText(words)).assertExists()

    @Test
    fun whoIsInTheCampSaysYouGetItsSongOnlyWhileItComes() = joinedWithNothingLoaded(sends = false) { _, _, _ ->
        seesMembers()
        val you = compose.activity.getString(R.string.camp_you)
        yourRowSays(you)
        val file = IncomingFile("file-9", null, lantern, SongFile("h-lantern", "mp3", "file-9", "huddle.example", 4_000_000, parts = 1, expiresAt = Long.MAX_VALUE, key = "key", token = "token"), FileStage.RECEIVING, at = System.currentTimeMillis())
        incoming(mapOf("file-9" to file))
        yourRowSays("$you · ${sharedWords("camp_getting_song")}")
        incoming(mapOf("file-9" to file.copy(stage = FileStage.EXPIRED)))
        yourRowSays(you)
        // Over this phone's own music too.
        queues(songsPlaying)
        runCatching { shows(hasText(TITLE) and inPlayer) }
        compose.onNode(hasText(TITLE) and inPlayer).assertExists()
        yourRowSays(you)
        incoming(emptyMap())
        yourRowSays(you)
        incoming(mapOf("file-9" to file))
        yourRowSays("$you · ${sharedWords("camp_getting_song")}")
    }

    @Test
    fun aMemberWhoPausedWithNothingLoadedPlaysBackIntoTheCamp() = joinedWithNothingLoaded(sends = true) { camp, nav, follows ->
        runBlocking { camp.paused() }
        compose.waitForIdleAnyTime()
        assertEquals(StepOut.PAUSED, camp.view.value.away)
        follows()
        assertEquals("paused here", listOf<FullScreen>(FullScreen.Player), nav.state.views)
        compose.onNode(hasText(sharedWords("camp_sync_paused_here")) and inPlayer, useUnmergedTree = true).assertExists()
        button(sharedWords("camp_leave")).assertIsEnabled()
        val play = button(compose.activity.getString(R.string.player_play))
        play.assertIsEnabled().performClick()
        runCatching {
            compose.waitUntil("back in the Camp", 10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                camp.view.value.away == null
            }
        }
        assertEquals("Play goes to the Camp, not to a player with no song", null to CampPhase.LISTENING, camp.view.value.let { it.away to it.phase })
        compose.runOnIdle { assertEquals(emptyList<String>(), asked) }
        play.assertIsNotEnabled()
    }

    @Test
    fun aCampsPlayerWithNothingLoadedIsWholeWhileItSlidesAway() = joinedWithNothingLoaded(sends = true, slides = true) { camp, nav, _ ->
        runBlocking { camp.leave() }
        closes(nav, "the Camp left, the player")
        assertEquals(CampPhase.LEFT, camp.view.value.phase)
        compose.waitForIdleAnyTime()
        compose.onNode(hasText(sharedWords("camp_with", "Kit")) and inPlayer, useUnmergedTree = true).assertExists()
        button(sharedWords("camp_leave")).assertExists()
    }

    @Test
    fun aCampRejoinedWhileThePlayerSlidesAwayClosesItTooOnceLeftWithNothingLoaded() = joinedWithNothingLoaded(sends = true, slides = true) { camp, nav, _ ->
        button(sharedWords("camp_leave")).performClick()
        closes(nav, "the Camp left, the player")
        // The shell's player takes no touches as it slides away, so Library's card under it does.
        val rejoin = hasText(sharedWords("camp_rejoin")) and hasClickAction()
        shows(rejoin)
        compose.onNode(rejoin).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil("Rejoin opens the player again", 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            camp.view.value.phase == CampPhase.JOINING && nav.state.views == listOf<FullScreen>(FullScreen.Player)
        }
        button(sharedWords("camp_leave")).performClick()
        closes(nav, "the Camp left again, the player")
        assertEquals(CampPhase.LEFT, camp.view.value.phase)
    }

    @Test
    fun aHostThatSendsNoSongsIsNamedAndNothingSaysThisPhonesMusicPlays() = joinedWithNothingLoaded(sends = false) { _, _, follows ->
        val notSending = hasText(sharedWords("camp_not_sending", "Kit")) and inPlayer
        compose.onNode(notSending, useUnmergedTree = true).assertExists()
        compose.onNode(hasText(sharedWords("camp_sync_waiting", "Kit")) and inPlayer, useUnmergedTree = true).assertExists()
        for (words in listOf("camp_filling", "camp_sync_filling")) compose.onAllNodesWithText(sharedWords(words), useUnmergedTree = true).assertCountEquals(0)
        // The heart and More promise no download.
        heartAndMoreSay(sharedWords("camp_not_sending", "Kit"))
        // A friend's old card of the same song says nothing of the Camp's own file.
        val file = SongFile("h-lantern", "mp3", "file-9", "huddle.example", 4_000_000, parts = 1, expiresAt = Long.MAX_VALUE, key = "key", token = "token")
        incoming(mapOf("file-9" to IncomingFile("file-9", "f-rook", lantern, file, FileStage.EXPIRED, at = System.currentTimeMillis())))
        compose.onNode(notSending, useUnmergedTree = true).assertExists()
        heartAndMoreSay(sharedWords("camp_not_sending", "Kit"))
        // Its file, still coming since before Kit stopped sending: it comes.
        incoming(mapOf("file-9" to IncomingFile("file-9", null, lantern, file, FileStage.RECEIVING, at = System.currentTimeMillis())))
        compose.onNode(hasText(sharedWords("camp_getting", lantern.title, "Kit")) and inPlayer, useUnmergedTree = true).assertExists()
        heartAndMoreSay(sharedWords("camp_wait_download"))
        // And then it could not come: that, not the host.
        incoming(mapOf("file-9" to IncomingFile("file-9", null, lantern, file, FileStage.EXPIRED, at = System.currentTimeMillis())))
        compose.onNode(hasText(sharedWords("huddle_file_expired")) and inPlayer, useUnmergedTree = true).assertExists()
        heartAndMoreSay(sharedWords("huddle_file_expired"))
        // A song of this phone's plays for it now.
        queues(songsPlaying)
        incoming(emptyMap())
        compose.onNode(hasText(TITLE) and inPlayer).assertExists()
        val fills = { for (words in listOf("camp_filling", "camp_sync_filling")) compose.onNode(hasText(sharedWords(words)) and inPlayer, useUnmergedTree = true).assertExists() }
        fills()
        // A friend's card of the Camp's song that waits for a tap doesn't come by itself.
        for (stage in listOf(FileStage.HELD, FileStage.OTHER_COPY)) {
            incoming(mapOf("file-9" to IncomingFile("file-9", "f-rook", lantern, file, stage, at = System.currentTimeMillis())))
            fills()
        }
        incoming(emptyMap())
        // And that song is removed from this phone.
        queues(QueueBook())
        follows()
        compose.onNode(notSending, useUnmergedTree = true).assertExists()
        compose.onNode(hasText(sharedWords("camp_sync_waiting", "Kit")) and inPlayer, useUnmergedTree = true).assertExists()
    }

    @Test
    fun aCampsSheetStaysOpenAsItsFirstSongLoadsAndThePlayerClosesOnceTheCampIsOverWithNothingLoaded() = joinedWithNothingLoaded(sends = true) { camp, nav, follows ->
        button(sharedWords("camp_settings")).performClick()
        val speaker = hasContentDescription(sharedWords("camp_late"))
        shows(speaker)
        queues(songsPlaying)
        runCatching { shows(hasText(TITLE) and inPlayer) }
        compose.onNode(hasText(TITLE) and inPlayer).assertExists()
        compose.onNode(speaker).assertExists()
        queues(QueueBook())
        follows()
        assertEquals("in the Camp", listOf<FullScreen>(FullScreen.Player), nav.state.views)
        // The Camp's song comes again, and nothing plays for it.
        for (words in listOf(sharedWords("camp_getting", lantern.title, "Kit"), sharedWords("camp_sync_getting", "Kit"))) compose.onNode(hasText(words) and inPlayer, useUnmergedTree = true).assertExists()
        camp(camp.view.value.copy(phase = CampPhase.ENDED))
        closes(nav, "the Camp over")
        // Open on this phone's own song before the Camp, and that song gone in it.
        queues(songsPlaying)
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        runCatching { shows(hasText(TITLE) and inPlayer) }
        compose.onNode(hasText(TITLE) and inPlayer).assertExists()
        camp(camp.view.value.copy(phase = CampPhase.LISTENING))
        queues(QueueBook())
        compose.waitForIdle()
        assertEquals("its song gone in the Camp", listOf<FullScreen>(FullScreen.Player), nav.state.views)
        camp(camp.view.value.copy(phase = CampPhase.ENDED))
        closes(nav, "that Camp over")
        // Out of a Camp, as before.
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        closes(nav, "out of a Camp")
    }

    @Test
    fun aMemberWhoMayControlSkipsASongThatIsNotHereAndHandedTheCampSkipsAndEndsItThere() = joinedWithNothingLoaded(sends = false, control = CampControl.EVERYONE) { camp, nav, follows ->
        val activity = compose.activity
        fun camps(who: String) {
            for (label in listOf(R.string.player_previous, R.string.player_next)) runCatching { button(activity.getString(label)).assertIsEnabled() }.onFailure { throw AssertionError("$who, ${activity.getString(label)}", it) }
            button(activity.getString(R.string.player_play)).assertIsNotEnabled()
        }
        camps("a member who may control")
        // A seek moves nobody: there is no song's place to seek from. A control would be a child of the steer's scope at once.
        compose.runOnIdle {
            val seek = checkNotNull(steer)
            val scope = seek.javaClass.declaredFields.single { it.type == CoroutineScope::class.java }.apply { isAccessible = true }.get(seek) as CoroutineScope
            seek(CampAction.SEEK, 60_000)
            assertEquals("a seek with no song", 0, scope.coroutineContext.job.children.count())
        }
        fun asks() = sentTo(campKit).filterIsInstance<Message.CampSignal>().filter { it.type == CampSignalType.CONTROL }.map { it.action }
        for (taps in 1..2) {
            button(activity.getString(R.string.player_previous)).performClick()
            compose.waitUntil("Kit is asked for Previous $taps", 10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                asks().count { it == CampAction.PREVIOUS } == taps
            }
        }
        assertEquals("what Kit is asked", listOf<CampAction?>(CampAction.PREVIOUS, CampAction.PREVIOUS), asks())
        compose.waitForIdle()
        // Kit leaves, and passes the mic.
        runBlocking { withTimeout(30.seconds) { camp.received(campKit, Message.CampSignal("m-hand", System.currentTimeMillis(), CAMP_ID, CampSignalType.HAND_OVER)) } }
        shows(hasText(sharedWords("camp_yours")) and inPlayer, unmerged = true)
        follows()
        assertEquals("handed the Camp", listOf<FullScreen>(FullScreen.Player), nav.state.views)
        camps("its host now")
        // Its songs play on for the others, so none ran out; this phone says why it is silent.
        fun notHere(song: CardSong) = hasText("${song.title} · ${sharedWords("player_not_on_phone")}") and inPlayer
        compose.onNode(notHere(lantern), useUnmergedTree = true).assertExists()
        for (words in listOf("camp_filling", "camp_sync_ran_out")) compose.onAllNodesWithText(sharedWords(words), useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(hasContentDescription(sharedWords("player_not_on_phone")) and inPlayer).assertCountEquals(2)
        button(activity.getString(R.string.player_next)).performClick()
        compose.waitUntil("the Camp goes on to its next song, looked for here", 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            camp.view.value.let { it.state?.hash == "h-bell" && "h-bell" in it.lookedUp }
        }
        follows()
        shows(notHere(bell), unmerged = true)
        assertEquals("the Camp skips, not the player", emptyList<String>(), asked)
        button(sharedWords("camp_end")).performClick()
        val end = hasText(sharedWords("camp_end_all")) and hasClickAction()
        shows(end)
        compose.onNode(end).performScrollTo().performClick()
        says(sharedWords("camp_ended_recap"))
        assertEquals(CampPhase.ENDED, camp.view.value.phase)
        closes(nav, "the Camp ended, the player")
    }

    @Test
    fun leaveInCampSettingsOverThePlayerWithNothingLoadedNamesNoSong() = joinedWithNothingLoaded(sends = false) { _, nav, _ ->
        button(sharedWords("camp_settings")).performClick()
        val leave = hasText(sharedWords("camp_leave_camp")) and hasClickAction()
        shows(leave)
        compose.onNode(leave).performScrollTo().performClick()
        says(sharedWords("camp_left_card"))
        closes(nav, "the Camp left, the player")
    }

    @Test
    fun theLeaveSheetOverThePlayerWithNothingLoadedNamesNoSong() = joinedWithNothingLoaded(sends = false, kit = campKit.copy(level = Messages.SOCIAL_LEVEL)) { _, nav, _ ->
        button(sharedWords("camp_leave")).performClick()
        val leave = hasText(sharedWords("camp_leave")) and hasClickAction()
        shows(leave)
        compose.onNode(leave).performScrollTo().performClick()
        says(sharedWords("camp_left_card"))
        closes(nav, "the Camp left, the player")
    }

    @Test
    fun theHostsEndWithNothingLoadedNamesNoSongAndClosesThePlayer() = joinedWithNothingLoaded(sends = false, told = true) { camp, nav, _ ->
        val now = checkNotNull(camp.view.value.state)
        runBlocking { camp.received(campKit, now.copy(id = "s-end", seq = now.seq + 1, ended = true)) }
        assertEquals(CampPhase.ENDED, camp.view.value.phase)
        says(sharedWords("camp_ended_recap"))
        closes(nav, "Kit ended the Camp, the player")
    }

    @Test
    fun aCampThatEndsWhileThisPhoneJoinsSaysSoAsThePlayerCloses() = joinedWithNothingLoaded(sends = false, told = true, heard = false) { camp, nav, _ ->
        assertEquals(CampPhase.JOINING, camp.view.value.phase)
        runBlocking { camp.received(campKit, endedState(camp)) }
        assertEquals(CampPhase.ENDED, camp.view.value.phase)
        says(sharedWords("camp_ended_recap"))
        closes(nav, "Kit ended the Camp, the player")
    }

    /** Kit's Camp is over while this phone still joins, as [told] in that order: [words] are said, once, and the player closes. */
    private fun overWhileJoining(words: String, phase: CampPhase, told: (Camp) -> List<Message>) = joinedWithNothingLoaded(sends = false, told = true, heard = false) { camp, nav, _ ->
        assertEquals(CampPhase.JOINING, camp.view.value.phase)
        runBlocking { told(camp).forEach { camp.received(campKit, it) } }
        assertEquals(phase, camp.view.value.phase)
        says(words)
        toasts.current?.dismiss(acted = true)
        compose.waitUntil("\"$words\" goes", 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            toasts.current?.toast?.text != words
        }
        saysNothing()
        closes(nav, "Kit's Camp is over, the player")
    }

    private fun end(closing: String? = null) = Message.CampSignal("i-end", System.currentTimeMillis(), CAMP_ID, CampSignalType.END, closing = closing)

    private fun endedState(camp: Camp) = state.copy(id = "s-end", campId = CAMP_ID, serverMs = camp.serverNow()!!, ended = true)

    @Test
    fun anEndWhileThisPhoneJoinsSaysTheCampIsNotOpenAnyMoreAsThePlayerCloses() = overWhileJoining(sharedWords("camp_not_open", "Kit"), CampPhase.NONE) { listOf(end()) }

    @Test
    fun anEndWithAClosingLineWhileThisPhoneJoinsSaysTheCampIsNotOpenAnyMore() = overWhileJoining(sharedWords("camp_not_open", "Kit"), CampPhase.NONE) { listOf(end("goodnight")) }

    @Test
    fun anEndBeforeTheEndedStateWhileThisPhoneJoinsIsOneSentence() = overWhileJoining(sharedWords("camp_not_open", "Kit"), CampPhase.NONE) { camp -> listOf(end(), endedState(camp)) }

    @Test
    fun anEndAfterTheEndedStateWhileThisPhoneJoinsIsOneSentence() = overWhileJoining(sharedWords("camp_ended_recap"), CampPhase.ENDED) { camp -> listOf(endedState(camp), end()) }

    @Test
    fun aHostWhoseOnlySongIsDeletedFromThePhoneKeepsTheCampsQueueAndThePlayer() {
        // A host who started the Camp never has nothing loaded: the phone's copy of the Camp's queue is the Camp's to change
        // alone, so a song moved to the phone's trash never leaves that one (PlayerCore).
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        val part = object : CampPlayer by NotedPlayer() {
            override suspend fun playing(): CampNow {
                val card = CardSong(TITLE, null, null, 200_000)
                return CampNow(card, "h-only", 0, playing = true, next = emptyList(), queue = listOf(card to songs[0]))
            }
        }
        inACampWithKit(songsPlaying, part) { camp ->
            runBlocking { assertTrue("the Camp starts", withTimeout(30.seconds) { camp.start(listOf(campKit.id), CampSettings(autoSend = false)) }) }
            val core = PlayerGraph.core(compose.activity)
            val connection = PlayerGraph.connection(compose.activity)
            val source = QueueSource(SourceKind.CAMP, camp.view.value.campId!!, "Wren")
            fun all() = "queues ${core.book.value.queues.map { queue -> "${queue.source.kind} ${queue.items.map { it.song.path.substringAfterLast('/') }}" }}, " +
                "playing ${core.book.value.current?.source?.kind}, shown ${connection.ui.value?.queue?.source?.kind}, library ${connection.library.value?.all?.size}, away ${camp.view.value.away}, open ${nav.state.views}"
            // As the follower puts the Camp's song on.
            compose.runOnUiThread {
                core.campWrite { it.play(songs.take(1), 0, source, now = 2) }
                nav.show(FullScreen.Player)
            }
            compose.setContent {
                Shell(1f) {
                    CompositionLocalProvider(LocalNavigator provides nav) { if (FullScreen.Player in nav.state.views) PlayerView(Settings()) }
                }
            }
            val turns = turns(camp)
            follows(camp, turns)
            runCatching { shows(hasText(TITLE) and inPlayer) }
            assertEquals(all(), source, connection.ui.value?.queue?.source)
            compose.runOnUiThread { core.trashed(setOf(songs[1].path)) }
            assertEquals("a song of another queue goes: ${all()}", listOf(listOf(songs[0], songs[2])), core.book.value.queues.filter { it.source != source }.map { queue -> queue.items.map { it.song } })
            compose.runOnUiThread { core.trashed(setOf(songs[0].path)) }
            follows(camp, turns)
            assertEquals(all(), listOf(songs[0]), core.book.value.current?.takeIf { it.source == source }?.items?.map { it.song })
            assertNull(all(), camp.view.value.away)
            assertEquals(all(), listOf<FullScreen>(FullScreen.Player), nav.state.views)
            button(sharedWords("camp_end")).assertIsEnabled()
        }
    }

    @Test
    fun aFriendAskingToJoinTheAppsCampShowsItsNotificationTillKjbIsOpenedOrTheyAreAnswered() {
        val activity = compose.activity
        val manager = activity.getSystemService(NotificationManager::class.java)
        val notifications = shadowOf(manager)
        val words = sharedWords("camp_notice_knock")
        fun asks() = notifications.allNotifications.filter { it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == words }
        val part = object : CampPlayer by NotedPlayer() {
            override suspend fun playing(): CampNow = CampNow(lantern, "h-lantern", 0, playing = true, next = emptyList(), queue = listOf(lantern to songs[0]))
        }
        shadowOf(activity.application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        PhoneNotices(activity).knocked()
        assertEquals("without the permission", 0, asks().size)
        shadowOf(activity.application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        inACampWithKit(songsPlaying, part) { camp ->
            fun knocks(times: Int) {
                runBlocking { withTimeout(30.seconds) { camp.received(campKit, Message.CampSignal("m-join-$times", 0, camp.view.value.campId, CampSignalType.JOIN)) } }
                assertEquals("Kit asks", listOf("Kit"), camp.view.value.knocks.map { it.name })
                compose.waitUntil("Kit's ask shows, time $times", 10_000) { asks().size == 1 }
            }
            fun starts() = runBlocking { assertTrue("the Camp starts", withTimeout(30.seconds) { camp.start(emptyList(), CampSettings(join = CampJoin.ASK)) }) }
            starts()
            knocks(1)
            val shown = asks().single()
            assertEquals("the channel a phone may have since v4.2", "huddle_camp", shown.channelId)
            assertEquals("its name in the phone's settings", "Camps", manager.getNotificationChannel("huddle_camp").name)
            assertEquals(activity.getString(R.string.app_name), shown.extras.getString(Notification.EXTRA_TITLE))
            assertEquals("gone by itself with the ask's minute", Camp.ASK_JOIN_MS, shown.timeoutAfter)
            assertEquals("no name on it", emptyList<String>(), shown.extras.keySet().filter { "Kit" in shown.extras.get(it).toString() })
            assertEquals("its tap", MainActivity::class.java.name, shadowOf(shown.contentIntent).savedIntent.component?.className)
            runBlocking { withTimeout(30.seconds) { camp.letIn(campKit.id, yes = false) } }
            compose.waitUntil("Kit answered, its ask goes", 10_000) { asks().isEmpty() }
            knocks(2)
            runBlocking { withTimeout(30.seconds) { camp.end() } }
            compose.waitUntil("the Camp ended, the ask goes", 10_000) { asks().isEmpty() }
            starts()
            knocks(3)
            val up = manager.activeNotifications.single { it.notification.channelId == HuddlePush.CAMP.id }
            val front = AndroidUiGraph(activity, activity.resources, toasts).huddleInFront()
            try {
                assertEquals("KJB opened", 0, asks().size)
                // KJB makes its channels again with each notification, so one still deleted at the end says none was shown.
                manager.deleteNotificationChannel(HuddlePush.CAMP.id)
            } finally {
                runBlocking { front.cancelAndJoin() }
            }
            // Put up by the test: once Kit's answer takes it away, the app has nothing older left to show.
            manager.notify(up.id, up.notification)
            runBlocking { withTimeout(30.seconds) { camp.letIn(campKit.id, yes = false) } }
            compose.waitUntil("Kit answered after KJB was left", 10_000) { asks().isEmpty() }
            assertTrue("KJB left, the ask seen there isn't shown again", notifications.isChannelDeleted(HuddlePush.CAMP.id))
        }
    }

    /** [moment] said by the app's Camp, as one a friend's state or cue brings. */
    private fun said(moment: CampMoment) {
        @Suppress("UNCHECKED_CAST")
        val moments = Camp::class.java.getDeclaredField("_moments").apply { isAccessible = true }.get(HuddleGraph.camp(compose.activity)) as MutableSharedFlow<CampMoment>
        assertTrue(moments.tryEmit(moment))
    }

    /** Huddle's sends in [inTheAppsCamp]: each mailbox and the sealed message put in it. */
    private val sent = CopyOnWriteArrayList<Pair<String, String>>()

    /**
     * For each way to put a sheet away: whether [next] shows once [first] is put away, and whether nothing is left over the
     * app once [next] is too. [ask] asks both; [after] is the Camp between two ways.
     */
    private fun asksInARow(first: String, next: String, after: CampView = CampView(), ask: () -> Unit): Map<String, Pair<Boolean, Boolean>> = SHEET_WAYS.associateWith { way ->
        ask()
        compose.waitUntil(10_000) { compose.sheetShows(first) }
        answerAsk(way, first)
        val shown = compose.sheetShows(next)
        answerAsk(way, next)
        (shown to !ShadowDialog.getLatestDialog().isShowing).also {
            camp(after)
            compose.mainClock.advanceTimeBy(1_000)
        }
    }

    /** The ask that says [text] put away [way]. A knock's answer reads the friends on another thread first: one that came late took the next way's ask. */
    private fun answerAsk(way: String, text: String) {
        val view = HuddleGraph.camp(compose.activity).view
        val knocks = if (compose.sheetShows(text)) view.value.knocks.size else 0
        compose.putSheetAway(way, text)
        compose.waitUntil(10_000) { knocks == 0 || view.value.knocks.size < knocks }
        compose.waitForIdle()
    }

    private val eachInTurn = SHEET_WAYS.associateWith { true to true }

    @Test
    fun theNextAskInACampShowsHoweverTheOneBeforeItIsPutAway() {
        // Material never shows a sheet again that was put away: the next ask in its window was there unseen, over the whole app.
        val kit = friend.copy(id = "f-kit", name = "Kit", self = "s-kit")
        val hosting = CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw")
        val strangers = state.copy(members = listOf(CampMember("Rook", CampMemberState.LISTENING, "s-rook", meets = true), CampMember("Moss", CampMemberState.LISTENING, "s-moss", meets = true)))
        inTheAppsCamp(listOf(friend, kit)) {
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            val rows = mapOf(
                "asks to join" to asksInARow(sharedWords("camp_asks_join", "Auk"), sharedWords("camp_asks_join", "Kit")) {
                    camp(hosting.copy(knocks = listOf(CampKnock("f-auk", "Auk"), CampKnock("f-kit", "Kit"))))
                },
                "asks to invite" to asksInARow(sharedWords("camp_wants_invite", "Auk", "Moss"), sharedWords("camp_wants_invite", "Kit", "Rook")) {
                    camp(hosting.copy(brings = listOf(CampBring("f-auk", "Auk", "f-moss", "Moss"), CampBring("f-kit", "Kit", "f-rook", "Rook"))))
                },
                // In one Camp throughout: leaving it drops its friend requests on the Camp's own thread, late enough to take the next way's.
                "friend requests" to asksInARow(sharedWords("camp_wants_friends", "Rook"), sharedWords("camp_wants_friends", "Moss"), after = member.copy(state = strangers, keep = true)) {
                    camp(member.copy(state = strangers, keep = true, meets = listOf(CampMeet("s-rook", "Rook", "code-1"), CampMeet("s-moss", "Moss", "code-2"))))
                },
            )
            assertEquals(rows.mapValues { eachInTurn }, rows)
        }
    }

    @Test
    fun aSecondTapAsAnAskIsPutAwayDoesNotAnswerTheNextOneNobodySaw() {
        val kit = friend.copy(id = "f-kit", name = "Kit", self = "s-kit")
        val first = sharedWords("camp_asks_join", "Auk")
        val next = sharedWords("camp_asks_join", "Kit")
        inTheAppsCamp(listOf(friend, kit)) {
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            camp(CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw", knocks = listOf(CampKnock("f-auk", "Auk"), CampKnock("f-kit", "Kit"))))
            compose.waitUntil(10_000) { compose.sheetShows(first) }
            compose.mainClock.autoAdvance = false
            compose.dismissSheet("scrim", first)
            compose.waitUntil(10_000) {
                compose.mainClock.advanceTimeByFrame()
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(next).fetchSemanticsNodes().isNotEmpty()
            }
            // Tapped at every frame until the next card's top edge, 9 dp over its handle, is on the screen, or a tap answered it.
            var taps = 0
            while (taps < 60 && compose.onAllNodesWithText(next).fetchSemanticsNodes().isNotEmpty() && compose.onNodeWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot().top - 9.dp >= compose.onNode(hasContentDescription("Close sheet")).getUnclippedBoundsInRoot().bottom) {
                compose.dismissSheet("scrim", next)
                compose.mainClock.advanceTimeByFrame()
                taps++
            }
            assertTrue("tapped before it was seen, $taps times", taps in 1..59)
            compose.mainClock.advanceTimeBy(700)
            assertEquals("asks still, and came up at once", listOf("Kit") to true, HuddleGraph.camp(compose.activity).view.value.knocks.map { it.name } to compose.sheetShows(next))
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun theNextSongsOtherVersionIsAskedAboutHoweverTheOneBeforeItIsPutAway() {
        anotherVersion({ it }) {
            val both = HuddleGraph.camp(compose.activity).view.value
            val rows = asksInARow(lantern.title, "Brass Bell.mp3") { camp(both) }
            assertEquals(eachInTurn, rows)
        }
    }

    @Test
    fun anAskTheHostsGateKeepsComesBackWhenItIsPutAwayAndGoesOnceTheGateOpens() {
        // F-26: no answer goes while the host's gate holds after a freeze, so the ask stays.
        val hosted = HuddleGraph.camp(compose.activity)
        val gate = Camp::class.java.getDeclaredField("gate").apply { isAccessible = true }
        val asks = sharedWords("camp_asks_join", "Auk")
        inTheAppsCamp(listOf(friend)) {
            compose.setContent { Shell(1f) { CampAnswerSheets(rememberCampView()) } }
            gate.set(hosted, Class.forName("app.lyrify.huddle.Camp\$Gate").declaredConstructors.single { it.parameterCount == 2 }.apply { isAccessible = true }.newInstance(0L, true))
            try {
                camp(CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw", knocks = listOf(CampKnock("f-auk", "Auk"))))
                compose.waitUntil(10_000) { compose.sheetShows(asks) }
                val kept = SHEET_WAYS.associateWith { way ->
                    compose.putSheetAway(way, asks)
                    val seen = compose.sheetShows(asks)
                    compose.sheetTimeToComeBack()
                    Triple(hosted.view.value.knocks.map { it.name }, seen, compose.sheetShows(asks))
                }
                assertEquals("kept, seen once put away, and a second later", SHEET_WAYS.associateWith { Triple(listOf("Auk"), false, true) }, kept)
            } finally {
                gate.set(hosted, null)
            }
            compose.putSheetAway("content", asks)
            assertEquals(emptyList<CampKnock>(), hosted.view.value.knocks)
            assertFalse("its window is gone", ShadowDialog.getLatestDialog().isShowing)
        }
    }

    /** Made in [inTheAppsCamp]: a friend request's slot waits for this, the server's answer. */
    private var creating = CompletableDeferred(Unit)

    /** What the app's Camp sent [friend] in [inTheAppsCamp], opened with their key. */
    private fun sentTo(friend: Friend): List<Message> = sent.filter { it.first == friend.outBox }.mapNotNull { (box, data) ->
        HuddleCrypto.open(HuddleCrypto.decode(friend.outKey)!!, HuddleCrypto.decode(data)!!, box.encodeToByteArray())?.let(Messages::decode)
    }

    /** A player that only notes what the app's Camp asks of it: the host's controls and the songs it plays next. */
    private class NotedPlayer : CampPlayer {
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

        override fun endWith(songs: List<SongRef>, theirs: Set<String>) = Unit

        override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) = Unit

        override fun waitingMove(): Pair<Long, Long?>? = null

        override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit

        override fun pick(hash: String, nth: Int) = Unit

        override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()
    }

    @Test
    fun startACampNamesTheSongTheGraphsPlayerPlays() {
        // u-plan.md U2g: the Camp's sheets read KJB's player through UiGraph; a song from the library, as a Start needs.
        val song = song("Music/Made up/Paper Lantern.mp3", title = "Paper Lantern")
        val book = QueueBook().play(listOf(song.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        val playing = playerUi(book, Repeat.OFF, place = null, Transport(), library = Library.of(listOf(song), Settings()), now = 0)!!
        val title = shownTitle(playing, LibrarySettings())
        compose.setContent {
            Shell(1f, graph = { app -> object : UiGraph by app { override val player = object : PlayerUiPort by app.player { override val ui = MutableStateFlow<PlayerUi?>(playing) } } }) { CampSheetsHost(CampSheet.Start()) {} }
        }
        runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText(title, substring = true)).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(sharedWords("camp_start_text", title)).assertExists()
    }

    @Test
    fun campSettingsLateSpeakerIsTheGraphsOutputsOwn() {
        val settings = Lyrify.settings(compose.activity)
        runBlocking { settings.update { it.copy(camp = it.camp.copy(lateMs = mapOf("bluetooth:Buds" to 120))) } }
        try {
            compose.setContent { Shell(1f, graph = { app -> object : UiGraph by app { override val output = MutableStateFlow(OutputKey(OutputKind.BLUETOOTH, "Buds")) } }) { CampSheetsHost(CampSheet.Settings) {} } }
            val late = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, sharedWords("camp_late_ms", 120))
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(late).fetchSemanticsNodes().isNotEmpty() } }
            compose.onNode(late).assertExists()
        } finally {
            runBlocking { settings.update { it.copy(camp = it.camp.copy(lateMs = emptyMap())) } }
        }
    }

    @Test
    fun aSaveOnATemporaryCopyKeepsItThroughTheGraphsSongFiles() {
        val asked = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            Shell(1f, graph = { app ->
                object : UiGraph by app {
                    override val songFiles = object : SongFilesPort by app.songFiles {
                        override suspend fun keep(fileId: String, other: Boolean): KeepAnswer = KeepAnswer.NOT_READ.also { asked += fileId to other }
                    }
                }
            }) { CampSaveAsk(SongRef("${SongFiles.SCHEME}://file-9"), onDismiss = {}) {} }
        }
        compose.onNodeWithText(sharedWords("camp_save")).performClick()
        runCatching { compose.waitUntil(5_000) { toasts.current != null } }
        assertEquals(listOf("file-9" to false), asked)
        assertEquals(compose.activity.getString(R.string.launch_unreadable), toasts.current?.toast?.text)
    }

    @Test
    fun deleteMineMovesTheOtherVersionToTheTrashThroughTheGraph() {
        val trashed = mutableListOf<List<SongRef>?>()
        var acted: (() -> Unit)? = null
        val graph = { app: UiGraph ->
            object : UiGraph by app {
                override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(song(own.removePrefix("/storage/emulated/0/"))), Settings())))

                override val songTools = object : SongTools by app.songTools!! {
                    @Composable
                    override fun rememberMoveToTrash(): (List<Song>?, () -> Unit) -> Unit = { songs, onActed ->
                        trashed += songs?.map { it.ref }
                        acted = onActed
                    }
                }
            }
        }
        anotherVersion(graph) {
            compose.onNodeWithText(sharedWords("camp_delete_mine")).performClick()
            // While KJB's own dialog shows, the version's sheet waits under it.
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(sharedPlural("dupes_trash_title", 1, "1"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(sharedWords("camp_copies_title")).assertDoesNotExist()
            compose.onNodeWithText(sharedWords("dupes_trash_confirm")).performClick()
            compose.waitForIdle()
            assertEquals(listOf(listOf(SongRef(own))), trashed)
            // The Camp lists the song till the phone was asked for it; then the next version's sheet shows.
            assertEquals(setOf("h-lantern", "h-bell"), HuddleGraph.camp(compose.activity).view.value.duplicates.keys)
            compose.runOnIdle { acted?.invoke() }
            compose.waitUntil("the Camp asks about Brass Bell alone, in its sheet", 5_000) {
                HuddleGraph.camp(compose.activity).view.value.duplicates.keys == setOf("h-bell") && compose.onAllNodes(hasText(sharedWords("camp_copies_title"))).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    @Test
    fun deleteMineOnAndroidSaysSoWhenTheSongLeftTheLibraryAndTheCampKeepsAskingAboutIt() {
        // The app's own Move to trash, whose library has no such song.
        anotherVersion({ it }) {
            compose.onNodeWithText(sharedWords("camp_delete_mine")).performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(sharedPlural("dupes_trash_title", 1, "1"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(sharedWords("dupes_trash_confirm")).performClick()
            compose.waitUntil("the app says the song wasn't moved", 5_000) { toasts.current != null }
            assertEquals(compose.activity.getString(R.string.dupes_trash_failed), toasts.current?.toast?.text)
            assertEquals(setOf("h-lantern", "h-bell"), HuddleGraph.camp(compose.activity).view.value.duplicates.keys)
        }
    }

    @Test
    fun deleteMineForGoodSettlesItsOwnSongAloneAndAsksAgainAboutOneNotDeleted() {
        val bell = SongRef("/storage/emulated/0/Music/Made up/Brass Bell.mp3")
        val answers = mapOf(SongRef(own) to CompletableDeferred<Deleted?>(), bell to CompletableDeferred<Deleted?>())
        val graph = { app: UiGraph ->
            object : UiGraph by app {
                override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(answers.keys.map { song(it.path.removePrefix("/storage/emulated/0/")) }, Settings())))
                override val deleteSongs: suspend (List<Song>) -> Deleted? = { answers.getValue(it.single().ref).await() }
            }
        }
        fun asked() = compose.onAllNodes(hasText(sharedWords("camp_delete_mine"))).fetchSemanticsNodes().size
        fun duplicates() = HuddleGraph.camp(compose.activity).view.value.duplicates.keys
        anotherVersion(graph) {
            repeat(2) {
                compose.onNodeWithText(sharedWords("camp_delete_mine")).performClick()
                compose.waitForIdle()
                compose.onNodeWithText(sharedWords("lib_song_delete")).performClick()
                compose.waitForIdle()
            }
            assertEquals("both are being deleted", 0 to setOf("h-lantern", "h-bell"), asked() to duplicates())
            answers.getValue(SongRef(own)).complete(Deleted(listOf(SongRef(own)), left = 0))
            compose.waitUntil("Paper Lantern alone is settled", 5_000) { duplicates() == setOf("h-bell") }
            assertEquals(0, asked())
            answers.getValue(bell).complete(null)
            compose.waitUntil("the Camp asks about Brass Bell again", 5_000) { asked() == 1 }
            assertEquals(setOf("h-bell"), duplicates())
            // Put away by the person, it waits for the Camp's end.
            compose.onNodeWithText(sharedWords("camp_delete_mine")).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(sharedWords("remove_cancel")).performClick()
            compose.waitForIdle()
            assertEquals(0 to setOf("h-bell"), asked() to duplicates())
        }
    }

    @Test
    fun withNoTrashTheOtherVersionsSheetHasNoDeleteMine() {
        // u-plan.md D5 and 8.1: a row of a feature that is off is not drawn, and its slot is never asked.
        var asked = 0
        val graph = { app: UiGraph ->
            object : UiGraph by app {
                override val features = app.features.copy(trash = false)

                override val songTools = object : SongTools by app.songTools!! {
                    @Composable
                    override fun rememberMoveToTrash(): (List<Song>?, () -> Unit) -> Unit = app.songTools!!.rememberMoveToTrash().also { asked++ }
                }
            }
        }
        anotherVersion(graph) {
            compose.onNodeWithText(sharedWords("camp_keep_both")).assertExists()
            compose.onNodeWithText(sharedWords("camp_delete_mine")).assertDoesNotExist()
            assertEquals(0, asked)
        }
    }

    /**
     * A member's Camp whose host's copies of two songs are saved here, with this library's other version of each: the first
     * version's sheet shows under [graph], then [check].
     */
    private fun anotherVersion(graph: (UiGraph) -> UiGraph, check: () -> Unit) {
        val saved = File(compose.activity.filesDir, "Paper Lantern.mp3").apply { writeBytes(ByteArray(16)) }
        val savedBell = File(compose.activity.filesDir, "Brass Bell.mp3").apply { writeBytes(ByteArray(16)) }
        val file = SongFile("h-lantern", "mp3", "file-1", "huddle.example", 16, parts = 1, expiresAt = Long.MAX_VALUE, key = "key", token = "token")
        val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 180_000)
        try {
            incoming(
                mapOf(
                    "file-1" to IncomingFile("file-1", null, lantern, file, FileStage.SAVED, saved = saved.path),
                    "file-2" to IncomingFile("file-2", null, bell, file.copy(hash = "h-bell", fileId = "file-2"), FileStage.SAVED, saved = savedBell.path),
                ),
            )
            camp(member.copy(keep = true, duplicates = mapOf("h-lantern" to SongRef(own), "h-bell" to SongRef("/storage/emulated/0/Music/Made up/Brass Bell.mp3"))))
            compose.setContent { Shell(1f, graph) { CampAnswerSheets(rememberCampView()) } }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_copies_title"))).fetchSemanticsNodes().isNotEmpty() }
            check()
        } finally {
            camp(CampView())
            incoming(emptyMap())
            saved.delete()
            savedBell.delete()
        }
    }

    @Test
    fun theCampQueuesSongPlayingSaysWhyItsTemporaryCopyHasNoHeartThroughTheGraphsSongFiles() {
        // The app's song files, read through UiGraph (U2g): a temporary copy of the song playing, which the host keeps temporary.
        val copper = CardSong("Copper Sky", "Kestrel", null, 187_000)
        val file = SongFile("h-copper", "mp3", "file-1", "huddle.example", 16, parts = 1, expiresAt = Long.MAX_VALUE, key = "key", token = "token")
        val playing = ui("kjbfile://file-1")
        try {
            incoming(mapOf("file-1" to IncomingFile("file-1", null, copper, file, FileStage.SAVED, temporary = true)))
            camp(member.copy(state = state.copy(playing = false, song = copper, hash = "h-copper", membersKeep = false)))
            compose.setContent {
                Shell(1f, graph = { app -> object : UiGraph by app { override val player = object : PlayerUiPort by app.player { override val ui = MutableStateFlow<PlayerUi?>(playing) } } }) { CampQueue(onClose = {}) }
            }
            val why = sharedWords("camp_temp_host")
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(why)).fetchSemanticsNodes().isNotEmpty() } }
            compose.onAllNodes(hasContentDescription(why) and hasClickAction()).onFirst().assertExists()
        } finally {
            camp(CampView())
            incoming(emptyMap())
        }
    }

    @Composable
    private fun Shell(fontScale: Float, graph: (UiGraph) -> UiGraph = { it }, nav: Navigator = remember { Navigator(NavState.start(DockTab.LIBRARY)) }, content: @Composable () -> Unit) {
        val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
        val app = rememberAndroidUiGraph(toasts)
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides toasts, LocalUiGraph provides remember(app) { graph(app) }, LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            // The shell's double taps, whose favourite a Camp's Save hands its love to (fx14).
            CompositionLocalProvider(LocalDoubleTaps provides rememberDoubleTaps()) {
                LyrifyTheme(content = content)
            }
        }
    }

    private companion object {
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
        const val MARQUEE_TITLE = "A Made-up Song Whose Title Runs On and On Past Two Lines Easily Here"
        const val MARQUEE_ARTIST = "The Made-up Orchestra of Very Long Names"
        const val ARABIC_TITLE = "أغنية من تأليفنا عن أجراس الميناء تحت قمر نحاسي في ليلة صيفية طويلة"
        const val ARABIC_ARTIST = "فرقة الأسماء الطويلة جدا من المدينة القديمة على شاطئ البحر"

        /** The furthest [drift] looks, in px: 0.6 s at 30 dp a second is 54 px at xxhdpi. */
        const val DRIFT_REACH = 90

        /** A line's first word or so, in px, as [placeOf] looks for it. */
        const val WORD = 200

        // A Camp's id as KJB makes them, 22 base64url characters: a message that names another reads as none.
        const val CAMP_ID = "Camp-made-up-for-tests"
        val PARTS = listOf("the cover", "the title", "the progress bar", "Play", "the heart")
    }
}
