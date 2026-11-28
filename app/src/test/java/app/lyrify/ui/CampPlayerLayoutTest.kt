package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Message
import app.lyrify.huddle.SongFiles
import app.lyrify.library.LibraryGraph
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Transport
import app.lyrify.player.playerUi
import app.lyrify.settings.CampSettings
import app.lyrify.settings.DockTab
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Camp's player as the owner's two-phone test on 4.2 r4 asked (fx5): the Campfire header is one compact bar (the
 * cover was a small tile under it and "Lyrics" broke into "Lyri / cs"), the player's chrome in a Camp takes no more
 * height than outside one so the cover keeps its size, the Lyrics chip stays on one line, the heart and Add to are back
 * for the host and a member (on the member's own copy, waiting while a song file still arrives), and a member is told
 * once that Camp songs come to their phone. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class CampPlayerLayoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val toasts = ToastState()

    private val names = listOf("Aya", "Omar", "Lina", "Jude", "Tala", "Sami")

    /** The host's faces: you, then [guests] members. */
    private fun faces(guests: Int) = listOf(CampFace("Wren", "s-wren", you = true, host = true, away = false)) +
        names.take(guests).map { CampFace(it, "f-$it", you = false, host = false, away = false) }

    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)

    private val state = Message.CampState("s1", 0, "camp-1", 1, 1_000, 0, true, lantern, "h-lantern", members = listOf(CampMember("Aya", CampMemberState.LISTENING, "s-aya")))
    private val hosting = CampView(CampPhase.HOSTING, "camp-1", null, "Wren", state, ownQueue = true)
    private val member = CampView(CampPhase.LISTENING, "camp-1", "f-kit", "Kit", state)

    private fun ui(path: String): PlayerUi {
        val book = QueueBook().play(listOf(SongRef(path)), 0, QueueSource(SourceKind.CAMP, "camp-1", "Kit"), now = 1).book
        return playerUi(book, Repeat.OFF, place = null, Transport(), library = null, now = 0)!!
    }

    private val own = "/storage/emulated/0/Music/Made up/Paper Lantern.mp3"

    @Test
    fun theCampHeaderIsOneBarOfAtMost64DpWithOneOrSixGuestsAtFontOneAndOneAndAHalf() {
        var shown by mutableStateOf(1f to 1)
        compose.setContent {
            val (scale, guests) = shown
            Shell(scale) {
                key(shown) {
                    Box(Modifier.width(360.dp).testTag(BAND)) {
                        CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(guests), "", faces(guests), onClose = {}, onSettings = {})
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
    fun theCampsHeaderAndRowTakeNoMoreHeightThanThePlayersTopBarAndSecondRowSoTheCoverKeepsItsSize() {
        val ui = ui(own)
        val connection = PlayerGraph.connection(compose.activity)
        compose.setContent {
            Shell(1f) {
                Column(Modifier.width(360.dp)) {
                    Column(Modifier.testTag(CAMP)) {
                        CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(1), "", faces(6), onClose = {}, onSettings = {})
                        CampRow(hosting, ui, onQueue = {}, onLibrary = {}, onAddTo = {})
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
    }

    @Test
    fun theHostsCampRowHasTheHeartAndAddToOnTheSongPlaying() {
        var added: SongRef? = null
        compose.setContent { Shell(1f) { CampRow(hosting, ui(own), onQueue = {}, onLibrary = {}, onAddTo = { added = it }) } }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.lib_favourite_song)).performClick()
        compose.waitUntil(10_000) { runBlocking { LibraryGraph.favourites(compose.activity).songs.first() }.any { it.path == own } }
        compose.onNodeWithText(compose.activity.getString(R.string.player_menu_add_to)).performClick()
        compose.runOnIdle { assertEquals(own, added?.path) }
    }

    @Test
    fun aMembersHeartAndAddToActOnTheirOwnCopyAndWaitWhileTheSongFileStillArrives() {
        var added: SongRef? = null
        var playing by mutableStateOf(own)
        compose.setContent { Shell(1f) { CampRow(member, ui(playing), onQueue = {}, onLibrary = {}, onAddTo = { added = it }) } }
        // Their own copy: both as the host's.
        compose.onNodeWithText(compose.activity.getString(R.string.player_menu_add_to)).performClick()
        compose.runOnIdle { assertEquals(own, added?.path) }
        // The host's copy still arriving: both wait, and say why.
        added = null
        playing = "${SongFiles.SCHEME}://file-9"
        compose.waitForIdle()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.lib_favourite_song)).performClick()
        compose.waitUntil(5_000) { toasts.current?.toast?.text == compose.activity.getString(R.string.camp_wait_download) }
        compose.onNodeWithText(compose.activity.getString(R.string.player_menu_add_to)).performClick()
        compose.runOnIdle { assertNull(added) }
        assertFalse(runBlocking { LibraryGraph.favourites(compose.activity).songs.first() }.any { it.path == playing })
    }

    @Test
    fun aMemberIsToldInCampSettingsAndOnceAtTheirFirstCampThatItsSongsComeToTheirPhone() {
        val words = compose.activity.getString(R.string.camp_download_text)
        runBlocking { Lyrify.settings(compose.activity).update { it.copy(huddle = it.huddle.copy(joinNoteSeen = false)) } }
        var sheet by mutableStateOf(true)
        compose.setContent {
            Shell(1f) {
                if (sheet) {
                    CampSettingsSheet(false, controls = false, playing = true, rules = CampSettings(), lateMs = 0, onRules = {}, onLate = {}, onPauseAll = {}, onLeave = {}, onEnd = {}, onDismiss = {})
                } else {
                    CampAnswerSheets(member.copy(phase = CampPhase.JOINING, state = null))
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(words)).fetchSemanticsNodes().size == 1 }
        sheet = false
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(words)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(compose.activity.getString(R.string.camp_download_ok)).performClick()
        compose.waitUntil(10_000) { runBlocking { Lyrify.settings(compose.activity).settings.first() }.huddle.joinNoteSeen }
    }

    @Composable
    private fun Shell(fontScale: Float, content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalToasts provides toasts, LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            LyrifyTheme(content = content)
        }
    }

    private companion object {
        const val BAND = "band"
        const val CAMP = "camp"
        const val NORMAL = "normal"
    }
}
