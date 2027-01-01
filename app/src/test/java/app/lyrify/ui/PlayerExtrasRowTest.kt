package app.lyrify.ui

import android.content.ComponentName
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.books.Book
import app.lyrify.books.BookChapters
import app.lyrify.books.BookDriver
import app.lyrify.books.BookEntry
import app.lyrify.books.BookNow
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.BooksGraph
import app.lyrify.books.Chapter
import app.lyrify.books.Media3Chapters
import app.lyrify.books.PlayingBook
import app.lyrify.books.ReadChapters
import app.lyrify.books.bookSource
import app.lyrify.books.chaptersStamp
import app.lyrify.books.playingBook
import app.lyrify.books.toPlace
import app.lyrify.data.LedgerState
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.player.AbPart
import app.lyrify.player.CampPart
import app.lyrify.player.FakeExtrasPort
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerConnection
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.ShuffleStep
import app.lyrify.player.SleepTimer
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.Suggested
import app.lyrify.player.sleepAfter
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.InteractionKind
import app.lyrify.stats.InteractionLog
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.Target
import app.lyrify.stats.TargetKind
import app.lyrify.suggestions.MoodGraph
import app.lyrify.suggestions.MoodKeeper
import app.lyrify.suggestions.MoodNow
import app.lyrify.suggestions.MoodReason
import app.lyrify.suggestions.ReasonKind
import app.lyrify.suggestions.SuggestionsGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.io.File
import org.robolectric.shadows.ShadowSystemClock
import java.io.IOException
import java.time.Duration
import java.util.Locale
import kotlin.io.path.createTempDirectory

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
    private var direction by mutableStateOf(LayoutDirection.Ltr)
    private val toasts = ToastState()

    private val seed = song("Music/Made up/Harbour Glass.mp3", title = "Harbour Glass", artist = "Wren Calloway", album = "Tide Lines")
    private val playing = song("Music/Made up/Copper Sky.mp3", title = "Copper Sky", artist = "Auk Ellery", album = "Lantern Weather")

    private fun words(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    @After
    fun putBackTheLibrary() {
        compose.runOnUiThread {
            PlayerGraph.extras(compose.activity).change { it.copy(usual = Speed(), part = null) }
            PlayerGraph.extras(compose.activity).sleep.value = null
        }
        putBack()
        scope.cancel()
    }

    @Test
    fun everythingOnIsOneMoodChipOnOneLineUnderTheArtistAt360() = oneRow()

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun everythingOnIsOneMoodChipOnOneLineUnderTheArtistAt320() = oneRow()

    /**
     * Keep this mood's pick with its started-with reason, the help after early skips, the speed, the part and a timer all
     * on, at font 1.5 and 1: the cover's room, the cover and the artist where they are with the mood's and the part's chips; one mood
     * chip ("Not feeling it?") on one line with the others under the artist; no reason line, no "Keep this mood" pill and
     * no help chips on the player.
     */
    private fun oneRow() {
        player(Suggested.MOOD)
        for (scale in listOf(1.5f, 1f)) {
            fontScale = scale
            everything(on = false)
            compose.onAllNodesWithText(words(R.string.suggest_keep_mood)).assertCountEquals(1)
            val alone = places()
            everything(on = true)
            places().zip(alone).forEachIndexed { at, (now, before) ->
                assertEquals("${PLACES[at]}'s top at font $scale", before.top.value, now.top.value, 0.5f)
                assertEquals("${PLACES[at]}'s height at font $scale", before.bottom.value - before.top.value, now.bottom.value - now.top.value, 0.5f)
            }
            compose.onAllNodesWithText(sharedWords("suggest_mood_lost")).assertCountEquals(1)
            compose.onAllNodesWithText(words(R.string.suggest_keep_mood), substring = true).assertCountEquals(0)
            compose.onAllNodesWithText(words(R.string.suggest_mood_started, seed.title)).assertCountEquals(0)
            for (help in listOf(R.string.suggest_mood_first, R.string.suggest_mood_change)) compose.onAllNodesWithText(words(help)).assertCountEquals(0)
            // Where each chip is laid out, scrolled out of sight or not: past the row's end it is clipped to nothing.
            val chips = chipWords().map { compose.onNodeWithText(it).fetchSemanticsNode().let { node -> node.positionInRoot.y to node.size.height.toFloat() } }
            val artist = with(compose.density) { compose.onNodeWithText(ARTIST_LINE).getBoundsInRoot().bottom.toPx() }
            for ((at, chip) in chips.withIndex()) {
                assertTrue("${chipWords()[at]} at font $scale starts under the artist line", chip.first >= artist - 0.5f)
                assertEquals("${chipWords()[at]}'s top at font $scale", chips[0].first, chip.first, 2f)
                assertEquals("${chipWords()[at]}'s height at font $scale", chips[0].second, chip.second, 2f)
            }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun rightToLeftTheRowStartsInsideTheDetailsAndTheCrossIsWhole() {
        direction = LayoutDirection.Rtl
        fontScale = 1.5f
        player(Suggested.MOOD)
        everything(on = true)
        val width = compose.onRoot().fetchSemanticsNode().size.width
        // The details column keeps 24 dp each side (PlayerScreen.kt); laid out, not clipped by the row's scroll.
        val side = with(compose.density) { 24.dp.toPx() }
        val first = compose.onNodeWithText(sharedWords("suggest_mood_lost")).fetchSemanticsNode()
        assertTrue("the first chip's start ${first.positionInRoot.x + first.size.width} is inside the details' ${width - side}", first.positionInRoot.x + first.size.width <= width - side + 0.5f)
        val cross = compose.onNodeWithContentDescription(words(R.string.suggest_keep_mood_stop)).fetchSemanticsNode()
        assertTrue("the cross ${cross.positionInRoot.x}..${cross.positionInRoot.x + cross.size.width} is inside the details", cross.positionInRoot.x >= side - 0.5f && cross.positionInRoot.x + cross.size.width <= width - side + 0.5f)
    }

    /** The words of each chip [everything] turns on. */
    private fun chipWords(): List<String> = listOf(
        sharedWords("suggest_mood_lost"),
        sharedWords("speed_value", speedNumber(1.25f)),
        sharedWords("part_chip"),
        sharedPlural("sleep_songs_chip", SONGS_LEFT, plainNumber(SONGS_LEFT.toLong())),
    )

    @Test
    fun notFeelingItOpensTheDrawerWithTheHelpFirstThenWhyThisWithTheStartedReason() {
        player(Suggested.MOOD)
        everything(on = true)
        compose.onNodeWithText(sharedWords("suggest_mood_lost")).performClick()
        whyLoaded()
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
        whyLoaded()
        val order = listOf(R.string.suggest_why, R.string.suggest_mood_first, R.string.suggest_mood_change, R.string.suggest_keep_mood_stop).map { compose.onNodeWithText(words(it)).getBoundsInRoot().top }
        assertEquals("Why this?, the help, then Stop", order.sorted(), order)
        compose.onNodeWithText(words(R.string.suggest_mood_started, seed.title)).assertExists()
        compose.onNodeWithText(words(R.string.suggest_keep_mood_stop)).performClick()
        stopped()
    }

    /** Why this? holds its reasons and mix, worked out off the main thread: they grow the sheet, which moves what is read before them. */
    private fun whyLoaded() {
        val share = words(R.string.suggest_mix_share, 0).substringBefore('0')
        compose.waitUntil(30_000) { compose.onAllNodesWithText(share, substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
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
        val pill = sharedWords("suggest_pill", sharedWords("suggest_by_autoplay"))
        val top = compose.onNodeWithText(pill).getBoundsInRoot().top
        assertEquals("the pill's top and the speed's", top.value, compose.onNodeWithText(sharedWords("speed_value", speedNumber(1.25f))).getBoundsInRoot().top.value, 1f)
        compose.onAllNodesWithText(words(R.string.suggest_keep_mood), substring = true).assertCountEquals(0)
        compose.onNodeWithText(pill).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.suggest_why)).assertExists()
        compose.onNodeWithText(words(R.string.suggest_never)).assertExists()
        compose.onAllNodesWithText(words(R.string.suggest_keep_mood_stop)).assertCountEquals(0)
    }

    /** The cover's room, the cover and the artist line, where they are now. */
    private fun places(): List<DpRect> = listOf(
        compose.onNodeWithTag(PLAYER_FLIP_TAG).getBoundsInRoot(),
        compose.onNodeWithContentDescription(sharedWords("player_cover", playing.title)).getBoundsInRoot(),
        compose.onNodeWithText(ARTIST_LINE).getBoundsInRoot(),
    )

    /**
     * With [on], the speed at 1.25×, a timer and the mood's help after early skips; else only the mood's own chip (or the
     * pill). The part repeats either way: its handles above the bar (PlayerChips.kt PartHandles) take their room from the
     * cover's whatever the row holds.
     */
    private fun everything(on: Boolean) {
        val queue = PlayerGraph.core(compose.activity).book.value.current!!
        compose.runOnUiThread {
            val extras = PlayerGraph.extras(compose.activity)
            extras.change { it.copy(usual = if (on) Speed(1.25f) else Speed(), part = AbPart(queue.items[queue.index].song.path, 10_000, 20_000)) }
            extras.sleep.value = sleepAfter(SONGS_LEFT).takeIf { on }
        }
        @Suppress("UNCHECKED_CAST")
        val shown = MoodKeeper::class.java.getDeclaredField("shown").apply { isAccessible = true }.get(MoodGraph.keeper(compose.activity)) as MutableStateFlow<MoodNow?>
        shown.value = MoodNow(queue.id, mapOf(playing.path to MoodReason(ReasonKind.STARTED, seed.path)), chips = on).takeIf { queue.mood != null }
        compose.waitForIdle()
    }

    /**
     * The real player, its library the made-up one, playing [playing] as a suggestion [by] after [seed]: for
     * [Suggested.MOOD], in the queue that keeps [seed]'s mood. [over] is drawn over the player.
     */
    private fun player(by: Suggested, over: @Composable () -> Unit = {}): Unit = player(listOf(seed, playing), playing, over) {
        val book = QueueBook().play(listOf(seed.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book.let { if (by == Suggested.MOOD) it.moodOn() else it }
        val queue = book.current!!
        val fed = book.suggest(queue.id, listOf(queue.items[0].uid to playing.ref), by)
        fed.at(fed.current!!.items.last().uid, now = 2)
    }

    /** The real player, its library [songs], playing [shown] in the queues [queues] makes; [over] is drawn over it. */
    private fun player(songs: List<Song>, shown: Song, over: @Composable () -> Unit = {}, queues: () -> QueueBook) {
        val activity = compose.activity
        val library = LibraryGraph.putRepository(LibraryRepository(FakeLibrarySource(SongsRead.Songs(songs)), flowOf(Settings()), scope))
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
            core.ready.value && PlayerGraph.extras(activity).ready.value
        }
        compose.runOnUiThread { core.change { queues() } }
        compose.setContent { Shell(fontScale) { key(fontScale) { PlayerView(Settings()) }; over() } }
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            PlayerGraph.connection(activity).ui.value?.song?.path == shown.path
        }
        compose.waitForIdle()
    }

    /** The real player at the start of a book that is one file, [part], with what books.json [keeps] of it (three chapters its file does not name), for [check]. */
    private fun book(
        part: Song = song("Audiobooks/Lantern Keeper.m4b", title = "Lantern Keeper", durationMs = 900_000),
        keeps: BookState.(Book) -> BookState = { withChapters(it, chaptersStamp(part), listOf(Chapter(0, 300_000, null), Chapter(300_000, 600_000, null), Chapter(600_000, 900_000, null))) },
        over: @Composable () -> Unit = {},
        check: (Song) -> Unit,
    ) {
        val book = Library.of(listOf(part), Settings()).books.single()
        val books = BooksGraph.store(compose.activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            books.ready.value
        }
        val before = books.state.value
        try {
            compose.runOnUiThread { books.change { it.keeps(book) } }
            player(listOf(part), part, over) { QueueBook().play(listOf(part.ref), 0, bookSource(book), now = 1).book }
            check(part)
        } finally {
            compose.runOnUiThread { books.change { before } }
        }
    }

    @Test
    fun aBookSaysTheChapterPlayingAndWhichOfHowManyItIs() = book {
        compose.onNodeWithText("Chapter 1").assertExists()
        compose.onNodeWithText("Chapter 1 of 3").assertExists()
    }

    @Test
    fun aLongBookReadWithoutChaptersSaysSoWhereChaptersWouldBeAndOnATap() {
        val night = song("Audiobooks/Long Night.m4b", title = "Long Night", durationMs = 18_000_000)
        book(night, { withChapters(it, chaptersStamp(night), emptyList()) }) {
            compose.onAllNodesWithContentDescription(sharedWords("books_chapters")).assertCountEquals(0)
            compose.onAllNodesWithContentDescription("No chapters").assertCountEquals(1)
            compose.onNodeWithContentDescription("No chapters").performClick()
            waitFor { toasts.current?.toast?.text == "No chapters" }
        }
    }

    @Test
    fun aBookSaysNoChaptersOnceItsFileCouldNotBeReadAndNothingBefore() {
        // There is no such file: the app's own reader can't read it, once it is let go.
        val go = Channel<Unit>(1)
        inPlaceOf(BooksGraph, "chapters", { main ->
            BookChapters(BooksGraph.store(compose.activity), { path, durationMs ->
                go.receive()
                Media3Chapters(compose.activity).read(path, durationMs)
            }, main)
        }) {
            book(orchard, { this }) {
                readChapters()
                compose.onAllNodesWithContentDescription("No chapters").assertCountEquals(0)
                go.trySend(Unit)
                waitFor { shown("No chapters") }
            }
        }
    }

    private val orchard = song("Audiobooks/Quiet Orchard.m4b", title = "Quiet Orchard", durationMs = 900_000)

    private fun readChapters() {
        compose.runOnUiThread { BooksGraph.chapters(compose.activity).ensure(Library.of(listOf(orchard), Settings()).books.single()) }
        compose.waitForIdle()
    }

    private fun shown(label: String): Boolean = compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()

    /**
     * The player open on a book nothing is kept of, whose chapters arrive, after a read that fails if [failsFirst]: the second
     * row is drawn again with Chapters, and its other buttons still work. Where the row reads its states isn't told apart here.
     */
    private fun chaptersArrive(failsFirst: Boolean) {
        val reads = Channel<ReadChapters?>(1)
        lateinit var nav: Navigator
        inPlaceOf(BooksGraph, "chapters", { main -> BookChapters(BooksGraph.store(compose.activity), { _, _ -> reads.receive() }, main) }) {
            book(orchard, { this }, over = { nav = LocalNavigator.current }) {
                if (failsFirst) {
                    readChapters()
                    reads.trySend(null)
                    waitFor { shown("No chapters") }
                }
                readChapters()
                assertEquals("a failed read is said until a good one", failsFirst, shown("No chapters"))
                assertEquals(false, shown(sharedWords("books_chapters")))
                reads.trySend(ReadChapters(listOf(Chapter(0, 300_000, "Low Tide"), Chapter(300_000, 900_000, "Harbour Lights"))))
                waitFor { shown(sharedWords("books_chapters")) }
                assertEquals(false, shown("No chapters"))

                val (off, on) = listOf(R.string.lib_favourite_song, R.string.lib_unfavourite).map(compose.activity::getString)
                compose.onNodeWithContentDescription(off).performClick()
                waitFor { shown(on) }
                compose.onNodeWithContentDescription(on).performClick()
                waitFor { shown(off) }
                compose.onNodeWithContentDescription(sharedWords("nav_library")).performClick()
                assertEquals(1, nav.state.reselectsOf(DockTab.LIBRARY))
                compose.onNodeWithContentDescription(sharedWords("player_queue")).performClick()
                waitFor { compose.onAllNodesWithText(compose.activity.getString(R.string.queue_title)).fetchSemanticsNodes().isNotEmpty() }
            }
        }
    }

    @Test
    fun theSecondRowIsDrawnAgainWithChaptersThatArriveAndItsOtherButtonsStillWork() = chaptersArrive(failsFirst = false)

    @Test
    fun theSecondRowIsDrawnAgainWithChaptersReadAfterAFailedReadAndItsOtherButtonsStillWork() = chaptersArrive(failsFirst = true)

    @Test
    fun theChaptersSheetEndsWithHowManyMoreTheBookHas() {
        val tide = song("Audiobooks/Low Tide.m4b", title = "Low Tide", durationMs = 900_000)
        fun BookState.keeping(leftOut: Int) = withChapters(Library.of(listOf(tide), Settings()).books.single(), chaptersStamp(tide), listOf(Chapter(0, 900_000, "Harbour Lights")), leftOut)
        book(tide, { keeping(1_200) }) {
            compose.onNodeWithContentDescription(sharedWords("books_chapters")).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(sharedWords("books_chapters")).assertExists()
            compose.onNodeWithText("1200 more chapters not shown").assertExists()
            compose.runOnUiThread { BooksGraph.store(compose.activity).change { it.keeping(1) } }
            compose.waitForIdle()
            compose.onNodeWithText("1 more chapter not shown").assertExists()
            compose.runOnUiThread { BooksGraph.store(compose.activity).change { it.keeping(0) } }
            compose.waitForIdle()
            compose.onNodeWithText("not shown", substring = true).assertDoesNotExist()
            // In the phone's own digits.
            val before = Locale.getDefault()
            try {
                Locale.setDefault(Locale.forLanguageTag("ar-EG"))
                compose.runOnUiThread { BooksGraph.store(compose.activity).change { it.keeping(40) } }
                compose.waitForIdle()
                compose.onNodeWithText("\u0664\u0660 more chapters not shown").assertExists()
            } finally {
                Locale.setDefault(before)
            }
        }
    }

    @Test
    fun aBooksCoverOffersTheSwipeAloneAsItHasNoLyrics() = book { part ->
        compose.onNodeWithContentDescription("Cover of ${part.title}. Swipe to skip.").assertExists()
        compose.onNodeWithContentDescription(sharedWords("player_show_lyrics")).assertDoesNotExist()
    }

    @Test
    fun neverFromThePillKeepsItsUndoAfterTheNextSongTakesTheRowAway() {
        player(Suggested.AUTOPLAY)
        everything(on = false)
        compose.onNodeWithText(sharedWords("suggest_pill", sharedWords("suggest_by_autoplay"))).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.suggest_never)).performClick()
        val nevered = words(R.string.suggest_nevered)
        compose.waitUntil(10_000) { toasts.current?.toast?.text == nevered }
        // Wren's own song comes on: nothing is left in the row, which goes.
        compose.runOnUiThread { PlayerGraph.core(compose.activity).change { it.at(it.current!!.items.first().uid, now = 3) } }
        compose.waitForIdle()
        compose.onAllNodesWithText(sharedWords("suggest_pill", sharedWords("suggest_by_autoplay"))).assertCountEquals(0)
        assertEquals("the Never message with its Undo", nevered, toasts.current?.toast?.text)
    }

    @Test
    fun theNextSongClosesWhyThisOfTheSongBefore() {
        player(Suggested.MOOD)
        everything(on = false)
        compose.onNodeWithText(words(R.string.suggest_keep_mood)).performClick()
        whyLoaded()
        compose.runOnUiThread { PlayerGraph.core(compose.activity).change { it.at(it.current!!.items.first().uid, now = 3) } }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            PlayerGraph.connection(compose.activity).ui.value?.song?.path == seed.path
        }
        compose.waitForIdle()
        // The queue still keeps its mood: only the chip is left of it.
        compose.onAllNodesWithText(words(R.string.suggest_keep_mood)).assertCountEquals(1)
        compose.onAllNodesWithText(words(R.string.suggest_why)).assertCountEquals(0)
    }

    @Test
    fun aTapBeforeTheSongIsKnownOpensNothingThenOrOnceItIs() {
        var ui by mutableStateOf(moodUi(song = null))
        compose.setContent { Shell(1f) { ExtrasChips(ui, PlayerGraph.extras(compose.activity), camp = false, onSpeed = {}, onSleep = {}, onStopPart = {}) } }
        val chip = compose.onNodeWithText(words(R.string.suggest_keep_mood))
        chip.performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(words(R.string.suggest_why)).assertCountEquals(0)
        ui = ui.copy(song = seed)
        compose.waitForIdle()
        compose.onAllNodesWithText(words(R.string.suggest_why)).assertCountEquals(0)
        chip.performClick()
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.suggest_why)).assertExists()
    }

    @Test
    fun whereSuggestionsAreOffAMoodHasNoChipAndASuggestedSongNoPill() {
        var on by mutableStateOf(false)
        var ui by mutableStateOf(moodUi(seed))
        compose.setContent {
            Shell(1f) {
                val app = LocalUiGraph.current
                val graph = remember(app) { object : UiGraph by app { override val features get() = app.features.copy(suggestions = on) } }
                CompositionLocalProvider(LocalUiGraph provides graph) {
                    ExtrasChips(ui, PlayerGraph.extras(compose.activity), camp = false, onSpeed = {}, onSleep = {}, onStopPart = {})
                }
            }
        }
        compose.onAllNodesWithText(words(R.string.suggest_keep_mood)).assertCountEquals(0)
        on = true
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.suggest_keep_mood)).assertExists()
        on = false
        ui = ui.copy(queue = ui.queue.copy(mood = null), item = ui.item.copy(suggested = Suggested.AUTOPLAY))
        compose.waitForIdle()
        val pill = sharedWords("suggest_pill", sharedWords("suggest_by_autoplay"))
        compose.onAllNodesWithText(pill).assertCountEquals(0)
        on = true
        compose.waitForIdle()
        compose.onNodeWithText(pill).assertExists()
    }

    @Test
    fun aMoodHasNoChipWhileItsQueueTakesNoChanges() {
        val ui = moodUi(seed).let { it.copy(queue = it.queue.copy(source = QueueSource(SourceKind.CAMP, "camp-1", "Kit"))) }
        compose.setContent { Shell(1f) { ExtrasChips(ui, PlayerGraph.extras(compose.activity), camp = true, onSpeed = {}, onSleep = {}, onStopPart = {}) } }
        compose.onNodeWithText(words(R.string.suggest_keep_mood)).assertExists()
        @Suppress("UNCHECKED_CAST")
        val live = CampPart::class.java.getDeclaredField("_liveCamp").apply { isAccessible = true }.get(null) as MutableStateFlow<String?>
        try {
            live.value = "camp-1"
            compose.waitForIdle()
            compose.onAllNodesWithText(words(R.string.suggest_keep_mood)).assertCountEquals(0)
        } finally {
            live.value = null
        }
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.suggest_keep_mood)).assertExists()
    }

    /** [seed] playing in a queue that keeps its mood; [song]: as the library knows it, null before it does. */
    private fun moodUi(song: Song?): PlayerUi {
        val book = QueueBook().play(listOf(seed.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book.moodOn()
        return PlayerUi(book, book.current!!, book.current!!.items[0], song, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
    }

    @Test
    fun theSpeedThePartAndTheSleepChipEachLeadOnFromTheRealPlayer() {
        player(Suggested.AUTOPLAY)
        everything(on = true)
        val extras = PlayerGraph.extras(compose.activity)
        val (_, speed, part, sleep) = chipWords()
        compose.onNodeWithText(speed).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("speed_title")).assertExists()
        compose.onNodeWithText(sharedWords("speed_value", "1.5")).performClick()
        compose.waitForIdle()
        assertEquals(Speed(1.5f), extras.state.value.usual)
        compose.onNodeWithText(sharedWords("speed_done")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("speed_title")).assertDoesNotExist()
        compose.onNodeWithText(part).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(null, extras.state.value.part)
        compose.onNodeWithText(part).assertDoesNotExist()
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            toasts.current?.toast?.text == sharedWords("part_stopped")
        }
        compose.onNodeWithText(sleep).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("sleep_title")).assertExists()
        compose.onNodeWithText(sharedWords("sleep_turn_off")).performClick()
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            toasts.current?.toast?.text == sharedWords("sleep_turned_off")
        }
        assertEquals(null, extras.sleep.value)
        compose.onNodeWithText(sharedWords("sleep_title")).assertDoesNotExist()
    }

    @Test
    fun aBooksChipSaysTheBooksOwnSpeedNotTheMusics() {
        val activity = compose.activity
        val part = song("Audiobooks/Lantern Keeper.m4b", durationMs = 900_000)
        val library = Library.of(listOf(part), Settings())
        val queue = Queue("b", bookSource(library.books.single()), listOf(QueueItem(uid = 1, song = part.ref)))
        val ui = PlayerUi(QueueBook(listOf(queue), queue.id), queue, queue.current!!, part, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 900_000, repeat = Repeat.OFF, library = library)
        val books = BooksGraph.store(activity)
        val extras = PlayerGraph.extras(activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            books.ready.value && extras.ready.value
        }
        val before = books.state.value
        try {
            compose.runOnUiThread {
                extras.change { it.copy(usual = Speed(1.25f)) }
                books.change { it.withSpeed(library.books.single(), Speed(1.5f)) }
            }
            compose.setContent { Shell(1f) { ExtrasChips(ui, extras, camp = false, onSpeed = {}, onSleep = {}, onStopPart = {}) } }
            compose.onNodeWithText(sharedWords("speed_value", "1.5")).assertExists()
            compose.onNodeWithText(sharedWords("speed_value", "1.25")).assertDoesNotExist()
        } finally {
            compose.runOnUiThread { books.change { before } }
        }
    }

    @Test
    fun playOnSongInfoAndShareGoThroughTheGraphAndPlayOnSaysWhenNothingOpened() {
        val asked = mutableListOf<String>()
        val graph = object : UiGraph by uiGraph {
            override fun playOn(): Boolean = false.also { asked += "play on" }
            override fun songOpened(path: String) {
                asked += "opened $path"
            }
            override val shareSheet = object : ShareSheet {
                override fun shareText(text: String): Boolean = error("Share shares no text")

                override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String): Shared {
                    asked += "share ${songs.map(title)}"
                    return if (songs.isEmpty()) Shared.Failed(0) else Shared.Opened
                }
            }

            override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(playing), Settings())))
        }
        val item = QueueItem(uid = 1, song = playing.ref)
        val queue = Queue("q", QueueSource(SourceKind.SONGS, "songs", ""), listOf(item))
        val ui = PlayerUi(QueueBook(listOf(queue), queue.id), queue, item, playing, playing = true, positionMs = 0, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
        val extras = sheets(ui, graph)
        fun route(route: PlayerRoute, of: PlayerUi = ui) = compose.runOnIdle { assertTrue(extras.route(route, of, Settings().library, null)) }
        route(PlayerRoute.PLAY_ON)
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            toasts.current?.toast?.text == sharedWords("play_on_none")
        }
        route(PlayerRoute.SONG_INFO)
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodes(hasText(sharedWords("lib_info_title")) and hasText("Copper Sky")).fetchSemanticsNodes().isNotEmpty()
        }
        route(PlayerRoute.SHARE)
        // A song the library does not know has no file to share: the player says so.
        route(PlayerRoute.SHARE, ui.copy(song = null))
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            toasts.current?.toast?.text == "Couldn't share those songs"
        }
        assertEquals(listOf("play on", "opened ${playing.path}", "share [Copper Sky]", "share []"), asked)
    }

    @Test
    fun songInfoFromThePlayerIsNotedAsItsSongOpened() {
        val activity = compose.activity
        val kept = FakePlayLog()
        val noting = CoroutineScope(Dispatchers.Unconfined)
        val made = StatsGraph::class.java.getDeclaredField("interactions").apply { isAccessible = true }
        val before = made.get(StatsGraph)
        made.set(StatsGraph, InteractionLog(kept, noting))
        try {
            val graph = AndroidUiGraph(activity, activity.resources, toasts)
            val ui = moodUi(seed)
            val sheets = sheets(ui, graph)
            compose.runOnIdle { assertTrue(sheets.route(PlayerRoute.SONG_INFO, ui, Settings().library, null)) }
            compose.waitUntil("Song info is noted", 10_000) { kept.interactions.isNotEmpty() }
            assertEquals(listOf(InteractionKind.OPEN to Target(TargetKind.SONG, seed.path)), kept.interactions.map { it.kind to it.target })
        } finally {
            made.set(StatsGraph, before)
            noting.cancel()
        }
    }

    /** The player's sheets over [ui], none open yet. */
    private fun sheets(ui: PlayerUi, graph: UiGraph = uiGraph): PlayerExtrasUi {
        lateinit var extras: PlayerExtrasUi
        compose.setContent {
            Shell(1f) {
                CompositionLocalProvider(LocalUiGraph provides graph) {
                    extras = rememberPlayerExtras()
                    PlayerExtrasHost(extras, ui)
                }
            }
        }
        compose.waitForIdle()
        return extras
    }

    @Test
    fun aSleepTimerByTimeEndsItsMinutesFromTheTap() {
        val extras = PlayerGraph.extras(compose.activity)
        val sheets = sheets(moodUi(seed).copy(playing = true))
        val picks = listOf(
            Triple(ExtrasSheet.SLEEP, sharedWords("sleep_minutes_chip", plainNumber(15)), 15),
            Triple(ExtrasSheet.SLEEP_MINUTES, sharedWords("sleep_start"), 20),
        )
        for ((sheet, tapped, minutes) in picks) {
            compose.runOnIdle { sheets.open = sheet }
            val before = SystemClock.elapsedRealtime()
            compose.onNodeWithText(tapped).performClick()
            compose.waitForIdle()
            val timer = extras.sleep.value as SleepTimer.ByTime
            assertEquals(minutes to (sheet == ExtrasSheet.SLEEP_MINUTES), timer.minutes to timer.custom)
            assertTrue("$tapped ends ${timer.endsAt - before} ms from the tap", timer.endsAt - minutes * 60_000 in before..SystemClock.elapsedRealtime())
        }
    }

    @Test
    fun aBookmarkAndAPartOfASongPlayingStartWhereItIsNow() {
        val extras = PlayerGraph.extras(compose.activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            extras.ready.value
        }
        val before = extras.state.value
        val sheets = sheets(moodUi(seed))
        try {
            compose.runOnIdle {
                // At 1:02 five seconds ago.
                val ui = moodUi(seed).copy(playing = true, positionMs = 62_000, at = SystemClock.elapsedRealtime() - 5_000)
                for (route in listOf(PlayerRoute.BOOKMARK, PlayerRoute.REPEAT_PART)) assertTrue(sheets.route(route, ui, Settings().library, null))
            }
            assertEquals(listOf(67_000L), extras.state.value.bookmarksOf(seed.path).map { it.positionMs })
            assertEquals(67_000L, extras.state.value.part?.startMs)
        } finally {
            compose.runOnUiThread { extras.change { before } }
        }
    }

    @Test
    fun aBookmarkInTheSongSheetPlaysItsSongFromThereInsideTheQueuePlaying() {
        var closed = 0
        bookmarkPlays({ Column { SongBookmarks(seed.ref) { closed++ } } })
        assertEquals(1, closed)
    }

    @Test
    fun aBookmarkInToolsPlaysItsSongFromThereAndItsSongsLengthIsAtItsArtistsLinesEnd() = bookmarkPlays({ BookmarksPage {} }) {
        val artist = compose.onNodeWithText(seed.artist!!, useUnmergedTree = true).getBoundsInRoot()
        val length = compose.onNode(hasText("3:20") and hasAnySibling(hasText(seed.artist!!)), useUnmergedTree = true).getBoundsInRoot()
        assertTrue("the length ${length.left} starts after the artist ${artist.right}", length.left >= artist.right)
        assertEquals("on the same line", (artist.top + artist.bottom).value / 2, (length.top + length.bottom).value / 2, 2f)
    }

    /** [bookmarks] over the real player, with [seed]'s bookmark at 1:02 in them, for [check]; then a tap on it plays [seed] from there, in the queue playing. */
    private fun bookmarkPlays(bookmarks: @Composable () -> Unit, check: () -> Unit = {}) {
        // Its play asks the session's controller: here the service binds to nothing (ReorderHandleTest), else media3 gets a null name.
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        player(Suggested.AUTOPLAY, bookmarks)
        val core = PlayerGraph.core(compose.activity)
        val extras = PlayerGraph.extras(compose.activity)
        val before = extras.state.value
        val queue = core.book.value.currentId
        try {
            compose.runOnUiThread { extras.change { it.withBookmark(seed.ref, 62_000, "Tide in")!!.first } }
            val mark = sharedWords("bookmark_play_from", "1:02", "Tide in")
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithContentDescription(mark).fetchSemanticsNodes().isNotEmpty()
            }
            check()
            compose.onNodeWithContentDescription(mark).performClick()
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                core.book.value.current?.let { it.items[it.index].song.path } == seed.path
            }
            assertEquals(queue, core.book.value.currentId)
            assertEquals(62_000L, core.book.value.current?.positionMs)
            assertEquals(seed.path, extras.jumpingTo)
        } finally {
            compose.runOnUiThread {
                extras.change { before }
                extras.jumpingTo = null
            }
        }
    }

    @Test
    fun aChapterTappedInTheRealPlayersSheetPlaysItAndTheOnesBeforeItAreHeard() {
        val parts = listOf("Low Tide", "Wren's Watch", "Harbour Lights").mapIndexed { index, title -> song("Audiobooks/Folder Book/${index + 1}.mp3", title = title, album = "Folder Book", durationMs = 600_000) }
        val book = Library.of(parts, Settings()).books.single()
        // A chapter's tap asks the session's controller: here the service binds to nothing (ReorderHandleTest), else media3 gets a null name.
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        player(parts, parts.first()) { QueueBook().play(book.parts.map { it.ref }, 0, bookSource(book), now = 1).book }
        val core = PlayerGraph.core(compose.activity)
        fun chip(chapter: Int) = sharedWords("book_chapter_of", plainNumber(chapter.toLong()), plainNumber(3))
        fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            shows(chip(1))
        }
        compose.onNodeWithText(chip(1)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("books_chapters")).assertExists()
        compose.onAllNodesWithContentDescription(sharedWords("book_heard")).assertCountEquals(0)
        compose.onNodeWithText("Harbour Lights").performClick()
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.book.value.current?.current?.song?.path == parts[2].path
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            shows(chip(3))
        }
        compose.onNodeWithText(sharedWords("books_chapters")).assertDoesNotExist()
        compose.onNodeWithText(chip(3)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription(sharedWords("book_heard")).assertCountEquals(2)
    }

    @Test
    fun aBookInLibrarysBooksTabPlaysFromItsPlaceAndFromABookmarkAndNotABookKeepsItsToastAndUndoOnceTheSheetIsGone() = booksTab { tale, book, nav, starts ->
        val books = BooksGraph.store(compose.activity)
        val core = PlayerGraph.core(compose.activity)
        val cards = hasContentDescription(sharedWords("book_chapter_of", plainNumber(2), plainNumber(3)), substring = true)
        // The Continue row, then its card, each with music playing.
        for (at in 0..1) {
            compose.runOnUiThread {
                core.change { QueueBook().play(listOf(seed.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book }
                books.change { it.withPlace(book, BookPlace(0, 5_000), now = 2) }
            }
            waitFor { compose.onAllNodes(cards).fetchSemanticsNodes().size == 2 }
            compose.onAllNodes(cards)[at].performClick()
            waitFor { core.book.value.current?.current?.song?.path == tale.path }
            assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
            compose.runOnUiThread { nav.close(FullScreen.Player) }
        }
        assertEquals("the place it plays from", listOf(5_000L to 5_000L, 5_000L to 5_000L), starts)
        compose.runOnUiThread { PlayerGraph.extras(compose.activity).change { it.withBookmark(tale.ref, 6_000, "Tide in")!!.first } }
        val mark = sharedWords("bookmark_play_from", "0:06", "Tide in")
        compose.onAllNodes(cards).onLast().performTouchInput { longClick() }
        waitFor { compose.onAllNodesWithContentDescription(mark).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(mark).performClick()
        waitFor { compose.onAllNodesWithText(sharedWords("book_not")).fetchSemanticsNodes().isEmpty() }
        assertEquals("the bookmark's spot", listOf(6_000L to 6_000L), starts.drop(2))
        assertEquals("the player opened", listOf<FullScreen>(FullScreen.Player), nav.state.views)
        val marks = books.state.value.marks
        compose.onAllNodes(cards).onLast().performTouchInput { longClick() }
        waitFor { compose.onAllNodesWithText(sharedWords("book_not")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(sharedWords("book_not")).performClick()
        waitFor { tale.path in books.state.value.marks.notSongs && compose.onAllNodesWithText(sharedWords("book_not")).fetchSemanticsNodes().isEmpty() }
        waitFor { toasts.current?.toast?.text == sharedWords("book_unmarked") }
        // Its action, not a touch: the toast is the player's own here, under the page.
        compose.onNodeWithText(sharedWords("player_undo")).performSemanticsAction(SemanticsActions.OnClick)
        waitFor { books.state.value.marks == marks }
    }

    @Test
    fun aBooksSheetOffersStartOverOncePlayedAndMarkFinishedUntilItIsAndTheStoreKeepsBoth() = booksTab { _, book, _, _ ->
        val books = BooksGraph.store(compose.activity)
        fun entry() = books.state.value.entryOf(book)!!
        tap("book_mark_finished", sharedWords("book_not_started"), "book_mark_finished")
        assertEquals(true, entry().finished)
        tap("book_start_over", sharedWords("book_finished"), "book_start_over")
        assertEquals(false, entry().finished)
        compose.runOnUiThread { books.change { it.withPlace(book, BookPlace(0, 5_000), now = 2) } }
        tap("book_start_over", sharedWords("book_chapter_of", plainNumber(2), plainNumber(3)), "book_start_over", "book_mark_finished")
        assertEquals(BookPlace(), entry().place)
    }

    /** On the sheet of the book whose card says [status], which offers [offered] of its two marks: a tap on [row]. */
    private fun tap(row: String, status: String, vararg offered: String) {
        val cards = hasContentDescription(status, substring = true)
        waitFor { compose.onAllNodes(cards).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(cards).onLast().performTouchInput { longClick() }
        waitFor { compose.onAllNodesWithText(sharedWords("book_not")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(status, offered.toList(), listOf("book_start_over", "book_mark_finished").filter { compose.onAllNodesWithText(sharedWords(it)).fetchSemanticsNodes().isNotEmpty() })
        compose.onNodeWithText(sharedWords(row)).performClick()
        waitFor { compose.onAllNodesWithText(sharedWords("book_not")).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun theSheetsMarksReachTheBookInThePlayerWhichGoesToItsStartPausedWhenFinishedAndTheCardPlaysItFromThere() = booksTab { tale, book, nav, starts ->
        val books = BooksGraph.store(compose.activity)
        val port = FakeExtrasPort()
        val core = PlayerGraph.core(compose.activity)
        val library = Library.of(listOf(seed, tale), Settings())
        val driver = BookDriver(port, { PlayingBook(book, 0) }, books, goTo = { start -> core.upkeep { it.toPlace(start, library, now = 5).book } }, core::savePlace, core::started, MutableStateFlow(LibraryState.Ready(library))) { 5 }
        fun placed() = core.change { QueueBook().play(listOf(tale.ref), 0, bookSource(book), now = 1).book.place(0, 5_000) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            compose.runOnUiThread {
                scope.launch { driver.run() }
                placed()
                driver.playingChanged(true)
                port.positionMs = 5_000
                // Looked at now: heard, however quick the tap.
                driver.playingChanged(true)
            }
            tap("book_mark_finished", sharedWords("book_not_started"), "book_mark_finished")
            assertEquals("it plays on", false, port.playing)
            compose.runOnUiThread {
                // What sounds until the pause.
                port.positionMs = 5_300
                driver.playingChanged(false)
                driver.stopped()
            }
            assertEquals(true, books.state.value.entryOf(book)!!.finished)
            compose.onAllNodes(hasContentDescription(sharedWords("book_finished"), substring = true)).onLast().performClick()
            waitFor { starts.isNotEmpty() }
            assertEquals("the place the card plays from", listOf<Pair<Long, Long?>>(0L to 0L), starts)
            compose.runOnUiThread {
                nav.close(FullScreen.Player)
                placed()
            }
            tap("book_start_over", sharedWords("book_finished"), "book_start_over")
            waitFor { core.book.value.current?.positionMs == 0L }
        } finally {
            scope.cancel()
        }
    }

    /**
     * Library's Books tab over the real player, for [check]: its one book, never played, has its three chapters read, and
     * the starts are the place each play asked for and the place the player had right after.
     */
    private fun booksTab(check: (tale: Song, book: Book, nav: Navigator, starts: List<Pair<Long, Long?>>) -> Unit) {
        // The play asks the session's controller: here the service binds to nothing (ReorderHandleTest), else media3 gets a null name.
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        val books = BooksGraph.store(compose.activity)
        val extras = PlayerGraph.extras(compose.activity)
        waitFor { books.ready.value && extras.ready.value }
        val before = books.state.value
        val marks = extras.state.value
        lateinit var nav: Navigator
        val starts = mutableListOf<Pair<Long, Long?>>()
        val folder = createTempDirectory("kjb-books").toFile()
        try {
            // As on a fresh install: "Tap the cover for lyrics" is up when the book's sheet opens, whose last row keeps clear of it.
            runBlocking { Lyrify.settings(compose.activity).update { it.copy(playerUi = it.playerUi.copy(showLyrics = false, flipHintShown = false)) } }
            // A device test's file (tools/make_book_fixtures.py).
            val file = File("src/androidTest/assets/books/lantern-qt-only.m4b").copyTo(File(folder, "Lantern Tale.m4b"))
            val tale = song("Audiobooks/Lantern Tale.m4b", durationMs = 12_000).copy(ref = SongRef(file.path))
            val book = Library.of(listOf(seed, tale), Settings()).books.single()
            val core = PlayerGraph.core(compose.activity)
            val tabs = @Composable {
                nav = LocalNavigator.current
                val app = LocalUiGraph.current
                val graph = remember(app) {
                    val real = app.player
                    object : UiGraph by app {
                        override val player = object : PlayerUiPort by real {
                            override fun playFrom(songs: List<SongRef>, start: Int, positionMs: Long, source: QueueSource) {
                                real.playFrom(songs, start, positionMs, source)
                                starts += positionMs to core.book.value.current?.positionMs
                            }

                            override fun jumpTo(song: SongRef, positionMs: Long) {
                                real.jumpTo(song, positionMs)
                                starts += positionMs to core.book.value.current?.positionMs
                            }
                        }
                    }
                }
                CompositionLocalProvider(LocalUiGraph provides graph) { LibraryPage() }
            }
            player(listOf(seed, tale), seed, tabs) { QueueBook().play(listOf(seed.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book }
            // Not the heading of the same words on its page, which Library keeps drawn beside the tab shown.
            val tab = hasText(sharedWords("library_tab_books")) and hasClickAction()
            waitFor { compose.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(tab).performScrollTo().performClick()
            waitFor { books.state.value.entryOf(book)?.chapters?.size == 3 }
            check(tale, book, nav, starts)
        } finally {
            compose.runOnUiThread {
                books.change { before }
                extras.change { marks }
                extras.jumpingTo = null
            }
            folder.deleteRecursively()
        }
    }

    private fun waitFor(condition: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    @Test
    fun aBooksChapterIsNotLookedAtOnceTheAppIsStoppedAndIsRightAsItComesBack() {
        // U3b-5: it was looked at on a plain `delay`, twice a second in the background.
        val part = song("Audiobooks/Lantern Keeper.m4b", durationMs = 900_000)
        val library = Library.of(listOf(part), Settings())
        val book = library.books.single()
        val queue = Queue("b", bookSource(book), listOf(QueueItem(uid = 1, song = part.ref)))
        val books = BooksGraph.store(compose.activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            books.ready.value
        }
        val before = books.state.value
        // Each look finds the book's entry again.
        var looks = 0
        fun counted(entries: Map<String, BookEntry>) = object : Map<String, BookEntry> by entries {
            override fun get(key: String): BookEntry? = entries[key].also { looks++ }
        }
        fun later(ms: Long) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            compose.mainClock.advanceTimeBy(ms)
            compose.mainClock.advanceTimeByFrame()
        }
        try {
            compose.runOnUiThread {
                books.change { state -> state.withChapters(book, "stamp", listOf(Chapter(0, 10_000, "One"), Chapter(10_000, 20_000, "Two"), Chapter(20_000, 30_000, "Three"), Chapter(30_000, 900_000, "Four"))).let { it.copy(books = counted(it.books)) } }
            }
            compose.mainClock.autoAdvance = false
            val ui = PlayerUi(QueueBook(listOf(queue), queue.id), queue, queue.current!!, part, playing = true, positionMs = 5_000, at = SystemClock.elapsedRealtime(), speed = 1f, durationMs = 900_000, repeat = Repeat.OFF, library = library)
            var now: BookNow? = null
            compose.setContent { Shell(1f) { now = rememberBookNow(ui) } }
            later(1_000)
            assertEquals(0, now?.chapter)
            looks = 0
            later(6_000)
            assertEquals("it follows the chapter playing while the app is started", 1, now?.chapter)
            assertTrue("$looks looks in 6 s", looks > 2)
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            later(100)
            looks = 0
            later(9_900)
            assertEquals("looks while the app is stopped", 0, looks)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.mainClock.advanceTimeByFrame()
            assertEquals("right as KJB comes back", 2, now?.chapter)
            later(10_000)
            assertEquals("and goes on", 3, now?.chapter)
        } finally {
            compose.runOnUiThread { books.change { before } }
        }
    }

    @Test
    fun shuffleTurnedToSmartSaysTheMixAsItIsNowAndItsUndoGoesBackToPlainShuffle() {
        player(Suggested.AUTOPLAY)
        compose.onNodeWithContentDescription(words(R.string.player_shuffle_off)).performClick()
        compose.waitUntil(10_000) { toasts.current?.toast?.text == sharedWords("player_shuffled") }
        compose.onNodeWithContentDescription(words(R.string.player_shuffle_on)).performClick()
        val said = sharedWords("suggest_smart_on", plainNumber(runBlocking { SuggestionsGraph.suggestions(compose.activity).mix().oneIn }.toLong()))
        compose.waitUntil(10_000) { toasts.current?.toast?.text == said }
        compose.onNodeWithContentDescription(sharedWords("player_shuffle_smart")).assertExists()
        compose.runOnUiThread { toasts.current?.dismiss(acted = true) }
        compose.waitUntil(10_000) { PlayerGraph.core(compose.activity).book.value.current?.shuffleStep == ShuffleStep.SHUFFLE }
    }

    /** Over a connection no screen attaches: attached, the place's time is the one read from the session's player. */
    @Test
    fun theRealPlayersClockRunsOnWhileThePhoneSleeps() {
        player(Suggested.AUTOPLAY)
        ShadowSystemClock.simulateDeepSleep(Duration.ofHours(1))
        val slept = SystemClock.elapsedRealtime()
        val connection = PlayerConnection(compose.activity, PlayerGraph.core(compose.activity), LibraryGraph.repository(compose.activity), scope, BooksGraph.store(compose.activity))
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            connection.ui.value != null
        }
        val at = connection.ui.value!!.at
        assertTrue("$at is not in $slept..${SystemClock.elapsedRealtime()}", at in slept..SystemClock.elapsedRealtime())
    }

    @Test
    fun onTheLiveCampsQueueTheSecondRowOverTheRealPlayerHasNoShuffleAndNoRepeat() {
        val connection = PlayerGraph.connection(compose.activity)
        val queue = QueueBook().play(listOf(seed.ref), 0, QueueSource(SourceKind.CAMP, "camp-1", "Kit's Camp"), now = 1).book
        val ui = PlayerUi(queue, queue.current!!, queue.current!!.items[0], seed, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
        compose.setContent { Shell(1f) { SecondaryRow(ui, connection, onQueue = {}, onLibrary = {}) } }
        val toggles = listOf(R.string.player_shuffle_off, R.string.player_repeat_off).map { words(it) }
        for (toggle in toggles) compose.onNodeWithContentDescription(toggle).assertExists()
        @Suppress("UNCHECKED_CAST")
        val live = CampPart::class.java.getDeclaredField("_liveCamp").apply { isAccessible = true }.get(null) as MutableStateFlow<String?>
        try {
            live.value = "camp-1"
            compose.waitForIdle()
            for (toggle in toggles) compose.onNodeWithContentDescription(toggle).assertDoesNotExist()
            compose.onNodeWithContentDescription(sharedWords("player_queue")).assertExists()
        } finally {
            live.value = null
        }
    }

    @Composable
    private fun Shell(fontScale: Float, content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides toasts, LocalUiGraph provides rememberAndroidUiGraph(toasts), LocalDensity provides Density(LocalDensity.current.density, fontScale), LocalLayoutDirection provides direction) {
            LyrifyTheme(content = content)
        }
    }

    // What the player's sheets set before their file is read

    /** [check] with [owner]'s [field] holding [made] in place of the app's own, on a scope of its own. */
    private fun inPlaceOf(owner: Any, field: String, made: (CoroutineScope) -> Any?, check: () -> Unit) {
        val held = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        val before = held.get(owner)
        val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        held.set(owner, made(main))
        try {
            check()
        } finally {
            held.set(owner, before)
            main.cancel()
        }
    }

    /** `song-state.json` or `books.json`: it cannot be read while it [fails]. */
    private var fails = true

    private fun <T> read(kept: T): T = if (fails) throw IOException("read failed") else kept

    /** The file can be read, and is, by the store that waits for it ([readable]). */
    private fun readNow(readable: () -> Boolean) {
        fails = false
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            readable()
        }
        compose.waitForIdle()
    }

    /** The real player on [playing], its extras' file holding [kept] but not read yet; [check] gets them. */
    private fun beforeTheRead(kept: SongState, check: (PlayerExtras) -> Unit) = inPlaceOf(PlayerGraph, "extras", { main ->
        PlayerExtras(object : SongStateStorage {
            override suspend fun load(): SongState = read(kept)

            override suspend fun save(state: SongState): Boolean = true
        }, main)
    }) {
        player(Suggested.AUTOPLAY)
        check(PlayerGraph.extras(compose.activity))
    }

    @Test
    fun theAppsOwnExtrasFollowASongTheLibraryFindsMoved() {
        val here = song("Music/Made up/Copper Sky.mp3", id = 7)
        val source = FakeLibrarySource(SongsRead.Songs(listOf(here)))
        val moved = song("Music/Archive/Copper Sky.mp3", id = 7)
        // Read before a second one is made on the same file, which the file's store refuses.
        val own = PlayerGraph.extras(compose.activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            own.ready.value
        }
        val songs = LibraryRepository(source, flowOf(Settings()), scope)
        val library = LibraryGraph.putRepository(songs)
        putBack = { LibraryGraph.putRepository(library) }
        inPlaceOf(PlayerGraph, "extras", { null }) {
            val extras = PlayerGraph.extras(compose.activity)
            compose.waitUntil(30_000) {
                shadowOf(Looper.getMainLooper()).idle()
                extras.ready.value && songs.state.value is LibraryState.Ready
            }
            compose.runOnUiThread { extras.change { it.withPlace(here.ref, 60_000) } }
            source.result = SongsRead.Songs(listOf(moved))
            songs.refresh()
            val follows = runCatching {
                compose.waitUntil(30_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    moved.path in extras.state.value.places
                }
            }
            assertEquals("$follows", mapOf(moved.path to 60_000L), extras.state.value.places)
        }
    }

    /** The player's "⋯", then its row [name]. */
    private fun menu(name: String) {
        compose.onNodeWithContentDescription(sharedWords("player_more")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords(name)).performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test
    fun thisSongOnlyInASheetOpenedBeforeTheReadLeavesTheKeptUsualSpeedToTheOtherSongs() = beforeTheRead(SongState(usual = Speed(1.5f))) { extras ->
        menu("player_menu_speed")
        compose.onNodeWithText(sharedWords("speed_value", speedNumber(1.25f))).performClick()
        readNow { extras.readable }
        compose.onNodeWithText(sharedWords("speed_this_song")).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(mapOf(playing.path to Speed(1.25f)), extras.state.value.speeds)
        assertEquals(Speed(1.5f), extras.state.value.usual)
    }

    /** One bookmark of [playing] kept, at 1:01, with the id the first one made before the read gets too. */
    private val chorus = SongState().withBookmark(playing.ref, 61_000, "Chorus", addedAt = 5)!!.first

    /** "Bridge" written in the note dialog open now, the file read as it is written, and saved: on the bookmark at 0:00. */
    private fun noteWritten(extras: PlayerExtras) {
        compose.onNode(hasSetTextAction()).performTextInput("Bridge")
        readNow { extras.readable }
        compose.onNodeWithText(sharedWords("bookmark_save")).performClick()
        compose.waitForIdle()
        assertEquals(listOf(0L to "Bridge", 61_000L to "Chorus"), extras.state.value.bookmarksOf(playing.path).map { it.positionMs to it.note })
    }

    @Test
    fun aNewBookmarksNoteGoesToThatBookmarkWhenTheSongStateIsReadAsItIsWritten() = beforeTheRead(chorus) { extras ->
        menu("player_menu_bookmark")
        compose.onNodeWithText(sharedWords("bookmark_add_note")).performClick()
        compose.waitForIdle()
        noteWritten(extras)
    }

    @Test
    fun aNoteChangedInTheBookmarksListGoesToThatBookmarkWhenTheSongStateIsReadAsItIsWritten() = beforeTheRead(chorus) { extras ->
        compose.runOnUiThread { extras.change { it.withBookmark(playing.ref, 0, "", addedAt = 7)!!.first } }
        menu("bookmarks_title")
        compose.onNodeWithContentDescription(sharedWords("bookmark_edit", clock(0))).performClick()
        compose.waitForIdle()
        noteWritten(extras)
    }

    /**
     * [choose] while `books.json`, which keeps the book of [parts] at 10:00 of its [keptPart], is not read yet and the book was started: what it chose
     * stays. The chapters' reader is another one meanwhile: it keeps the store it was made over, for every test after.
     */
    private fun chosenBeforeTheRead(chosen: BookPlace, parts: List<Song> = listOf(song("Audiobooks/Lantern Keeper.m4b", title = "Lantern Keeper", durationMs = 900_000)), keptPart: Int = 0, choose: (Book, BookStore) -> Unit) = inPlaceOf(BooksGraph, "chapters", { null }) {
        val book = Library.of(parts, Settings()).books.single()
        inPlaceOf(BooksGraph, "store", { main ->
            BookStore(object : BookStorage {
                override suspend fun load(): BookState = read(BookState().withPlace(book, BookPlace(keptPart, 600_000), now = 1))

                override suspend fun save(state: BookState): Boolean = true
            }, main)
        }) {
            val books = BooksGraph.store(compose.activity)
            val core = PlayerGraph.core(compose.activity)
            compose.waitUntil(30_000) {
                shadowOf(Looper.getMainLooper()).idle()
                books.ready.value && core.ready.value
            }
            compose.runOnUiThread {
                // One player for all tests: not the queue the one before left.
                core.change { QueueBook() }
                books.change { it.withPlace(book, BookPlace(0, 5_000), now = 2) }
            }
            choose(book, books)
            readNow { books.readable }
            assertEquals(chosen, books.state.value.placeOf(book))
            // The player too, where a queue plays.
            core.book.value.current?.let { assertEquals(chosen, BookPlace(it.index, it.positionMs)) }
        }
    }

    /** [start] on the real player with [book] in its library, and the place it leads to kept as the book driver keeps it. */
    private fun played(book: Book, books: BookStore, place: BookPlace, start: () -> Unit) {
        player(book.parts, book.parts.first()) { QueueBook().play(listOf(book.parts.first().ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book }
        // The Play that follows asks the session's controller: here the service binds to nothing, and the Play is let go.
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        compose.runOnUiThread {
            start()
            assertEquals(place, playingBook(PlayerGraph.core(compose.activity).book.value.current, Library.of(book.parts, Settings()))?.let { BookPlace(it.partIndex, PlayerGraph.core(compose.activity).book.value.current!!.positionMs) })
            books.change { it.withPlace(book, place, now = 3) }
        }
    }

    @Test
    fun aBookPlayedFromABookmarkBeforeItsPlaceIsReadStaysThere() = chosenBeforeTheRead(BookPlace(0, 300_000)) { book, books ->
        played(book, books, BookPlace(0, 300_000)) { PlayerGraph.connection(compose.activity).jumpTo(book.parts.first().ref, 300_000) }
    }

    @Test
    fun anotherPartTappedInAListBeforeTheBooksPlaceIsReadStays() =
        chosenBeforeTheRead(BookPlace(1, 0), listOf("1", "2").map { song("Audiobooks/Tide Bell/$it.mp3", title = "Tide Bell $it", album = "Tide Bell", durationMs = 900_000) }) { book, books ->
            played(book, books, BookPlace(1, 0)) { PlayerGraph.connection(compose.activity).play(book.parts.map { it.ref }, 1, QueueSource(SourceKind.FOLDER, "folder", "Tide Bell")) }
        }

    /**
     * [go] from part [from] of a book playing to its part [to], the kept one, by the player's own controls before the kept
     * place is read: that part's start, as once it is, kept as the book driver keeps it.
     */
    private fun toTheKeptPart(from: Int, to: Int, go: () -> Unit) =
        chosenBeforeTheRead(BookPlace(to, 0), listOf("1", "2").map { song("Audiobooks/Tide Bell/$it.mp3", title = "Tide Bell $it", album = "Tide Bell", durationMs = 900_000) }, keptPart = to) { book, books ->
            player(book.parts, book.parts[from]) { QueueBook().play(book.parts.map { it.ref }, from, bookSource(book), now = 1).book }
            shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
            go()
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onRoot().fetchSemanticsNode()
                PlayerGraph.core(compose.activity).book.value.current?.index == to
            }
            compose.runOnUiThread {
                assertEquals(0L, PlayerGraph.core(compose.activity).book.value.current!!.positionMs)
                books.change { it.withPlace(book, BookPlace(to, 0), now = 3) }
            }
        }

    @Test
    fun nextToTheKeptPartBeforeTheBooksPlaceIsReadMeansItsStart() =
        toTheKeptPart(from = 0, to = 1) { compose.onNodeWithContentDescription(sharedWords("book_next_chapter")).performClick() }

    @Test
    fun previousToTheKeptPartBeforeTheBooksPlaceIsReadMeansItsStart() =
        toTheKeptPart(from = 1, to = 0) { compose.onNodeWithContentDescription(sharedWords("book_previous_chapter")).performClick() }

    @Test
    fun theKeptPartsChapterTappedBeforeTheBooksPlaceIsReadMeansItsStart() = toTheKeptPart(from = 0, to = 1) {
        compose.onNodeWithContentDescription(sharedWords("books_chapters")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Tide Bell 2").performClick()
    }

    @Test
    fun theCoversSwipeToTheKeptPartBeforeTheBooksPlaceIsReadMeansItsStart() =
        toTheKeptPart(from = 0, to = 1) { compose.onNodeWithContentDescription(sharedWords("book_cover", "Tide Bell 1")).performTouchInput { swipeLeft() } }

    /** A long press on [book]'s card on the Books tab, then its row [action]. */
    private fun onItsCard(book: Book, action: String) {
        player(book.parts, book.parts.first(), { LibraryPage() }) { QueueBook().play(listOf(book.parts.first().ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book }
        val tab = hasText(sharedWords("library_tab_books")) and hasClickAction()
        waitFor { compose.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(tab).performScrollTo().performClick()
        compose.waitForIdle()
        // Under the Continue row, which has no menu: the book's own card.
        val shown = compose.onAllNodesWithContentDescription(book.title, substring = true)
        shown[shown.fetchSemanticsNodes().lastIndex].performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords(action)).performClick()
        compose.waitForIdle()
    }

    @Test
    fun startOverBeforeTheBooksPlaceIsReadStays() = chosenBeforeTheRead(BookPlace()) { book, _ -> onItsCard(book, "book_start_over") }

    @Test
    fun aBookMarkedFinishedAndHeardAgainBeforeItsPlaceIsReadStaysThere() = chosenBeforeTheRead(BookPlace(0, 20_000)) { book, books ->
        onItsCard(book, "book_mark_finished")
        // Played again from its start, as the book driver keeps it.
        compose.runOnUiThread {
            PlayerGraph.core(compose.activity).change { QueueBook().play(book.parts.map { it.ref }, 0, bookSource(book), now = 1).book.place(0, 20_000) }
            books.keep(book, BookPlace(0, 20_000), now = 3, listenedTo = true)
        }
    }

    private companion object {
        const val ARTIST_LINE = "Auk Ellery · Lantern Weather"
        val PLACES = listOf("the cover's room", "the cover", "the artist line")
        const val SONGS_LEFT = 3
    }
}
