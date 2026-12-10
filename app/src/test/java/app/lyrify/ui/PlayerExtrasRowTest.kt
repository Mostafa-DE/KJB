package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.Suggested
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.suggestions.MoodGraph
import app.lyrify.suggestions.MoodKeeper
import app.lyrify.suggestions.MoodNow
import app.lyrify.suggestions.MoodReason
import app.lyrify.suggestions.ReasonKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The solo player's extras under the artist line (the owner on 4.5: four stacked rows squeezed the lyrics card; design
 * 2C with 2E's drawer): one line that scrolls sideways; Keep this mood shows one chip, "Not feeling it?" after early
 * skips, whose words open its drawer (Why this?, with "Because you started with" and the help) and whose cross stops the
 * mood; with the mood off a suggestion keeps its pill. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class PlayerExtrasRowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var putBack: () -> Unit = {}
    private var fontScale by mutableStateOf(1f)
    private val toasts = ToastState()

    private val seed = song("Music/Made up/Harbour Glass.mp3", title = "Harbour Glass", artist = "Wren Calloway", album = "Tide Lines")
    private val playing = song("Music/Made up/Copper Sky.mp3", title = "Copper Sky", artist = "Auk Ellery", album = "Lantern Weather")

    private fun words(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    @After
    fun putBackTheLibrary() {
        compose.runOnUiThread { PlayerExtras.of(compose.activity).change { it.copy(usual = Speed()) } }
        putBack()
        scope.cancel()
    }

    @Test
    fun everythingOnIsOneMoodChipOnOneLineUnderTheArtistAt360() = oneRow()

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun everythingOnIsOneMoodChipOnOneLineUnderTheArtistAt320() = oneRow()

    /**
     * Keep this mood's pick with its started-with reason, the help after early skips and the speed all on, at font 1 and
     * 1.5: one mood chip ("Not feeling it?") beside the speed on one line under the artist; no reason line, no "Keep this
     * mood" pill and no help chips on the player; and the cover and the artist where they are with the mood's chip alone.
     */
    private fun oneRow() {
        player(Suggested.MOOD)
        for (scale in listOf(1f, 1.5f)) {
            fontScale = scale
            everything(on = false)
            compose.onAllNodesWithText(words(R.string.suggest_keep_mood)).assertCountEquals(1)
            val alone = places()
            everything(on = true)
            compose.onAllNodesWithText(words(R.string.suggest_mood_lost)).assertCountEquals(1)
            compose.onAllNodesWithText(words(R.string.suggest_keep_mood), substring = true).assertCountEquals(0)
            compose.onAllNodesWithText(words(R.string.suggest_mood_started, seed.title)).assertCountEquals(0)
            for (help in listOf(R.string.suggest_mood_first, R.string.suggest_mood_change)) compose.onAllNodesWithText(words(help)).assertCountEquals(0)
            val chips = listOf(words(R.string.suggest_mood_lost), words(R.string.speed_value, speedNumber(1.25f))).map { compose.onNodeWithText(it).getBoundsInRoot() }
            val artist = compose.onNodeWithText(ARTIST_LINE).getBoundsInRoot()
            for (chip in chips) {
                assertTrue("a chip at font $scale starts above the artist line's end", chip.top >= artist.bottom)
                assertEquals("a chip's top at font $scale", chips[0].top.value, chip.top.value, 1f)
                assertEquals("a chip's height at font $scale", chips[0].bottom.value - chips[0].top.value, chip.bottom.value - chip.top.value, 1f)
            }
            places().zip(alone).forEachIndexed { at, (now, before) ->
                assertEquals("${PLACES[at]}'s top at font $scale", before.top.value, now.top.value, 0.5f)
                assertEquals("${PLACES[at]}'s height at font $scale", before.bottom.value - before.top.value, now.bottom.value - now.top.value, 0.5f)
            }
        }
    }

    @Test
    fun notFeelingItOpensTheDrawerWithTheHelpFirstThenWhyThisWithTheStartedReason() {
        player(Suggested.MOOD)
        everything(on = true)
        compose.onNodeWithText(words(R.string.suggest_mood_lost)).performClick()
        compose.waitForIdle()
        val first = compose.onNodeWithText(words(R.string.suggest_mood_first)).getBoundsInRoot()
        val change = compose.onNodeWithText(words(R.string.suggest_mood_change)).getBoundsInRoot()
        val why = compose.onNodeWithText(words(R.string.suggest_why)).getBoundsInRoot()
        assertTrue("the help comes before Why this?", first.top < change.top && change.top < why.top)
        compose.onNodeWithText(words(R.string.suggest_mood_started, seed.title)).assertExists()
        compose.onNodeWithText(words(R.string.suggest_keep_mood_stop)).assertExists()
        // A suggested song keeps Not now and Never.
        compose.onNodeWithText(words(R.string.suggest_never)).assertExists()
    }

    @Test
    fun keepThisMoodOpensWhyThisThenTheHelpThenStopWhichStopsTheMood() {
        player(Suggested.MOOD)
        everything(on = false)
        compose.onNodeWithText(words(R.string.suggest_keep_mood)).performClick()
        compose.waitForIdle()
        val order = listOf(R.string.suggest_why, R.string.suggest_mood_first, R.string.suggest_mood_change, R.string.suggest_keep_mood_stop).map { compose.onNodeWithText(words(it)).getBoundsInRoot().top }
        assertEquals("Why this?, the help, then Stop", order.sorted(), order)
        compose.onNodeWithText(words(R.string.suggest_mood_started, seed.title)).assertExists()
        compose.onNodeWithText(words(R.string.suggest_keep_mood_stop)).performClick()
        stopped()
    }

    @Test
    fun theMoodChipsCrossStopsTheMood() {
        player(Suggested.MOOD)
        everything(on = false)
        compose.onNodeWithContentDescription(words(R.string.suggest_keep_mood_stop)).performClick()
        stopped()
    }

    @Test
    fun theCrossIsA48DpTargetAndATapBesideItsMiddleStillStopsTheMood() {
        player(Suggested.MOOD)
        everything(on = false)
        val cross = compose.onNodeWithContentDescription(words(R.string.suggest_keep_mood_stop))
        cross.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        val touch = cross.fetchSemanticsNode().touchBoundsInRoot
        val least = with(compose.density) { 48.dp.toPx() }
        assertTrue("the cross's touch area ${touch.size} is at least 48 dp both ways", touch.width >= least && touch.height >= least)
        val at = cross.getBoundsInRoot()
        // 8 dp toward the words from the cross's middle.
        compose.onRoot().performTouchInput { click(Offset(((at.left + at.right) / 2 - 8.dp).toPx(), ((at.top + at.bottom) / 2).toPx())) }
        stopped()
    }

    /** The mood stopped: its chip and its drawer gone, and its pick no longer says "Keep this mood". */
    private fun stopped() {
        compose.waitUntil(10_000) { PlayerGraph.core(compose.activity).book.value.current?.mood == null }
        compose.waitForIdle()
        compose.onAllNodesWithText(words(R.string.suggest_keep_mood), substring = true).assertCountEquals(0)
        compose.onAllNodesWithText(words(R.string.suggest_why)).assertCountEquals(0)
    }

    @Test
    fun anAutoplayPickWithTheMoodOffKeepsItsPillBesideTheSpeedAndItsWhyThisHasNoMoodInIt() {
        player(Suggested.AUTOPLAY)
        everything(on = true)
        val pill = words(R.string.suggest_pill, words(R.string.suggest_by_autoplay))
        val top = compose.onNodeWithText(pill).getBoundsInRoot().top
        assertEquals("the pill's top and the speed's", top.value, compose.onNodeWithText(words(R.string.speed_value, speedNumber(1.25f))).getBoundsInRoot().top.value, 1f)
        compose.onAllNodesWithText(words(R.string.suggest_keep_mood), substring = true).assertCountEquals(0)
        compose.onNodeWithText(pill).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.suggest_why)).assertExists()
        compose.onNodeWithText(words(R.string.suggest_never)).assertExists()
        compose.onAllNodesWithText(words(R.string.suggest_keep_mood_stop)).assertCountEquals(0)
    }

    /** The cover and the artist line, where they are now. */
    private fun places(): List<DpRect> = listOf(
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.player_cover, playing.title)).getBoundsInRoot(),
        compose.onNodeWithText(ARTIST_LINE).getBoundsInRoot(),
    )

    /** With [on], the speed at 1.25× and the mood's help after early skips; else only the mood's own chip (or [Suggested.AUTOPLAY]'s pill). */
    private fun everything(on: Boolean) {
        val queue = PlayerGraph.core(compose.activity).book.value.current!!
        compose.runOnUiThread { PlayerExtras.of(compose.activity).change { it.copy(usual = if (on) Speed(1.25f) else Speed()) } }
        @Suppress("UNCHECKED_CAST")
        val shown = MoodKeeper::class.java.getDeclaredField("shown").apply { isAccessible = true }.get(MoodGraph.keeper(compose.activity)) as MutableStateFlow<MoodNow?>
        shown.value = MoodNow(queue.id, mapOf(playing.path to MoodReason(ReasonKind.STARTED, seed.path)), chips = on).takeIf { queue.mood != null }
        compose.waitForIdle()
    }

    /**
     * The real player, its library the made-up one, playing [playing] as a suggestion [by] after [seed]: for
     * [Suggested.MOOD], in the queue that keeps [seed]'s mood.
     */
    private fun player(by: Suggested) {
        val activity = compose.activity
        val library = LibraryGraph.putRepository(LibraryRepository(FakeLibrarySource(SongsRead.Songs(listOf(seed, playing))), flowOf(Settings()), scope))
        // The player's connection is made once per process, over the library of its time: made again over this one.
        val made = PlayerGraph::class.java.getDeclaredField("connection").apply { isAccessible = true }
        val connection = made.get(PlayerGraph)
        made.set(PlayerGraph, null)
        val keeper = MoodGraph.keeper(activity)
        putBack = {
            @Suppress("UNCHECKED_CAST")
            (MoodKeeper::class.java.getDeclaredField("shown").apply { isAccessible = true }.get(keeper) as MutableStateFlow<MoodNow?>).value = null
            made.set(PlayerGraph, connection)
            LibraryGraph.putRepository(library)
        }
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value && PlayerExtras.of(activity).ready.value
        }
        compose.runOnUiThread {
            core.change {
                val book = QueueBook().play(listOf(seed.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book.let { if (by == Suggested.MOOD) it.moodOn() else it }
                val queue = book.current!!
                val fed = book.suggest(queue.id, listOf(queue.items[0].uid to playing.ref), by)
                fed.at(fed.current!!.items.last().uid, now = 2)
            }
        }
        compose.setContent { Shell(fontScale) { key(fontScale) { PlayerView(Settings()) } } }
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            PlayerGraph.connection(activity).ui.value?.song?.path == playing.path
        }
        compose.waitForIdle()
    }

    @Test
    fun neverFromThePillKeepsItsUndoAfterTheNextSongTakesTheRowAway() {
        player(Suggested.AUTOPLAY)
        everything(on = false)
        compose.onNodeWithText(words(R.string.suggest_pill, words(R.string.suggest_by_autoplay))).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.suggest_never)).performClick()
        val nevered = words(R.string.suggest_nevered)
        compose.waitUntil(10_000) { toasts.current?.toast?.text == nevered }
        // Wren's own song comes on: nothing is left in the row, which goes.
        compose.runOnUiThread { PlayerGraph.core(compose.activity).change { it.at(it.current!!.items.first().uid, now = 3) } }
        compose.waitForIdle()
        compose.onAllNodesWithText(words(R.string.suggest_pill, words(R.string.suggest_by_autoplay))).assertCountEquals(0)
        assertEquals("the Never message with its Undo", nevered, toasts.current?.toast?.text)
    }

    @Composable
    private fun Shell(fontScale: Float, content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides toasts, LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            LyrifyTheme(content = content)
        }
    }

    private companion object {
        const val ARTIST_LINE = "Auk Ellery · Lantern Weather"
        val PLACES = listOf("the cover", "the artist line")
    }
}
