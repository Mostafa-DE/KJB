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
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onFirst
import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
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
                        CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(guests + 1), compose.activity.getString(R.string.camp_control_you), "", faces(guests), onClose = {}, onSettings = {})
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
                    CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(7), compose.activity.getString(R.string.camp_control_you), "", faces(6), onClose = {}, onSettings = {})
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
                        CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(guests + 1, "Aya".takeIf { guests == 1 }), who, "", faces(guests), onClose = {}, onSettings = {})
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
    fun theCampsHeaderAndRowTakeNoMoreHeightThanThePlayersTopBarAndSecondRowSoTheCoverKeepsItsSize() {
        val ui = ui(own)
        val connection = PlayerGraph.connection(compose.activity)
        compose.setContent {
            Shell(1f) {
                // The player's content is 312 dp wide on a 360 dp phone (24 dp each side).
                Column(Modifier.width(312.dp)) {
                    Column(Modifier.testTag(CAMP)) {
                        CampBand(compose.activity.getString(R.string.camp_yours), CampSync.Live(7), compose.activity.getString(R.string.camp_control_you), "", faces(6), onClose = {}, onSettings = {})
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
        compose.onNodeWithText(activity.getString(R.string.camp_end)).performClick()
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
        compose.onNodeWithText(activity.getString(R.string.camp_leave)).assertExists()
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
        compose.onNodeWithText(activity.getString(R.string.lib_more)).performClick()
        compose.runOnIdle { assertNull(more) }
        assertFalse(runBlocking { LibraryGraph.favourites(activity).songs.first() }.any { it.path == playing })
    }

    @Test
    fun endAsksFirstEndCampForEveryoneWithCancelAndEnd() {
        compose.setContent { Shell(1f) { CampSheetsHost(CampSheet.End) {} } }
        val activity = compose.activity
        compose.onNodeWithText(activity.getString(R.string.camp_end_title)).assertExists()
        assertEquals("End Camp for everyone?", activity.getString(R.string.camp_end_title))
        compose.onNodeWithText(activity.getString(R.string.remove_cancel)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.camp_end)).assertExists()
    }

    @Test
    fun theTitleHasTheWholeWidthAndArtistAndAlbumAreOneLineCutAtItsEnd() {
        val song = song("Music/Made up/long.mp3", title = "A Made-up Song Whose Title Runs On and On Past Two Lines Easily Here", artist = "The Made-up Orchestra of Very Long Names", album = "An Album")
        val book = QueueBook().play(listOf(song.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        val ui = playerUi(book, Repeat.OFF, place = null, Transport(), library = Library.of(listOf(song), Settings()), now = 0)!!
        compose.setContent { Shell(1f) { Column(Modifier.width(312.dp).testTag(BAND)) { TitleAndLinks(ui, LibrarySettings(), book = null, onChapters = {}) } } }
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
