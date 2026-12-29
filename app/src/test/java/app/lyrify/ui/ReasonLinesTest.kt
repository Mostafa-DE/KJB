package app.lyrify.ui

import android.content.ComponentName
import android.os.Looper
import android.text.format.DateUtils
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import app.lyrify.BuildConfig
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.lyrics.Removal
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.Transport
import app.lyrify.settings.Adventure
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockTab
import app.lyrify.settings.NavSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayCounter
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayLogStore
import app.lyrify.stats.PlayStart
import app.lyrify.stats.PlayStats
import app.lyrify.stats.StartedBy
import app.lyrify.stats.StatsGraph
import app.lyrify.suggestions.MoodGraph
import app.lyrify.suggestions.MoodKeeper
import app.lyrify.suggestions.MoodNow
import app.lyrify.suggestions.MoodReason
import app.lyrify.suggestions.Reason
import app.lyrify.suggestions.ReasonKind
import app.lyrify.suggestions.SimilarArtist
import app.lyrify.suggestions.SimilarArtistSource
import app.lyrify.suggestions.SongTaste
import app.lyrify.suggestions.Suggestions
import app.lyrify.suggestions.SuggestionsGraph
import app.lyrify.suggestions.kept
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.datetime.toKotlinDayOfWeek

/**
 * A suggested song's line on the app's own pages: For you, the weekly mix, More like this and Up next. The row says why
 * the song came and Why this? says the same; one with no clear reason has no line, no gap and nothing more for TalkBack,
 * and its Why this? says so. And For you during the day, as its page, Insights and Library show it. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class ReasonLinesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val now = System.currentTimeMillis()

    /** The suggestions' clock. */
    @Volatile
    private var clock = now

    /** How often the suggestions were asked for anything: each asks for the library once. */
    private val reads = AtomicInteger()

    /** Run at each of those, before the library is given. */
    @Volatile
    private var onRead: () -> Unit = {}

    /** How often a taste was built: each asks once who is similar. */
    private val tastes = AtomicInteger()

    /** Run once the log was read whole, before the suggestions have it. */
    @Volatile
    private var onceRead: () -> Unit = {}

    /** The app's Suggestions as a start of KJB makes them, over what is kept in [folder]. */
    private lateinit var suggestionsAtAStart: () -> Suggestions

    private val log = FakePlayLog()
    private val source = FakeLibrarySource()

    /** Said, and not: two rows alike but for their line. */
    private val said = made("Copper Sky", artist = "Kestrel", genre = "Indie folk", id = 7)
    private val quiet = made("Paper Moss", artist = "Halden", genre = "Indie folk")
    private val seed = made("Harbour Glass", artist = "Mira Solen", genre = "Indie folk")

    private fun made(title: String, artist: String, genre: String?, id: Long? = null, folder: String = "Made up"): Song = song("Music/KJB test/$folder/$title.mp3", title = title, artist = artist, genre = genre, id = id)

    private val putBack = ArrayList<() -> Unit>()

    private fun text(id: Int, vararg args: Any) = compose.activity.getString(id, *args)

    /** The app's one Suggestions over made-up plays and the lists kept in [folder], in place of an earlier test's. */
    @Before
    fun theAppOverMadeUpSongs() {
        // Four in the morning, whenever this runs: the tests' clocks go hours ahead within the day.
        val zone = TimeZone.getDefault()
        putBack += { TimeZone.setDefault(zone) }
        dayEndsIn(minutes = 20 * 60)
        val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val songs = """"songs":[{"path":"${said.path}","bucket":"DISCOVER","why":{"type":"new_from","artist":"Kestrel"}},{"path":"${quiet.path}","bucket":"DISCOVER"}]"""
        folder.newFile("for-you.json").writeText("""{"day":"$today","said":true,$songs}""")
        folder.newFile("weekly-mix.json").writeText("""{"day":"$monday","said":true,$songs}""")
        folder.newFile("queue-reasons.json").writeText("""{"queues":[{"id":"made-up queue","songs":[{"path":"${said.path}","why":{"type":"follows","song":"${seed.path}"}}]}]}""")
        log.plays += listOf(seed to 19, quiet to 20, quiet to 21, quiet to 22, quiet to 23).map { (song, days) ->
            LoggedPlay(song.ref, now - days * DAY, song.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, song.durationMs))
        }.sortedBy { it.startedAt }
        val alike = object : SimilarArtistSource {
            override suspend fun similar(artists: Collection<String>) = mapOf("Mira Solen" to listOf(SimilarArtist("Halden", 0.5f))).filterKeys { it in artists }.also { tastes.incrementAndGet() }

            override suspend fun genres(artists: Collection<String>): Map<String, List<String>> = emptyMap()
        }
        val app = compose.activity.application
        val plays = object : PlayLogStore by log {
            override suspend fun all() = log.all().also { onceRead() }
        }
        val settings = Lyrify.settings(compose.activity)
        suggestionsAtAStart = {
            Suggestions(
                plays, { reads.incrementAndGet(); onRead(); (LibraryGraph.repository(app).state.value as? LibraryState.Ready)?.library }, { mapOf(quiet.ref to 0L) }, settings,
                forYouFile = File(folder.root, "for-you.json"), clock = { clock }, similar = alike, weeklyFile = File(folder.root, "weekly-mix.json"), queueReasonsFile = File(folder.root, "queue-reasons.json"),
            )
        }
        inPlace(SuggestionsGraph, "suggestions", suggestionsAtAStart())
        inPlace(StatsGraph, "counter", PlayCounter(log, MutableStateFlow(50), scope))
        source.result = SongsRead.Songs(listOf(seed, said, quiet))
        val library = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        putBack += { LibraryGraph.putRepository(library) }
        inPlace(PlayerGraph, "connection", null)
        waitFor("the library read") { LibraryGraph.repository(compose.activity).state.value is LibraryState.Ready }
    }

    @After
    fun putBackTheApp() {
        try {
            change { Settings().suggestions }
        } finally {
            compose.runOnUiThread { PlayerGraph.core(compose.activity).change { QueueBook() } }
            putBack.asReversed().forEach { it() }
            scope.cancel()
        }
    }

    /** [work] off the main thread, whose looper runs on meanwhile: a change of the settings waits for the one before it, which the app may have begun on the main thread. */
    private fun <T> done(work: suspend () -> T): T {
        val result = scope.async { work() }
        val end = System.nanoTime() + 30_000_000_000
        while (!result.isCompleted && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        check(result.isCompleted) { "nothing within 30 s" }
        return runBlocking { result.await() }
    }

    private fun change(edit: (SuggestionSettings) -> SuggestionSettings) {
        val store = Lyrify.settings(compose.activity)
        done { store.update { it.copy(suggestions = edit(it.suggestions)) } }
    }

    /** The phone's zone set so that its day has [minutes] left, or as it is [later] minutes on. */
    private fun dayEndsIn(minutes: Long, later: Long = 0) {
        val offset = Math.floorMod(1_440 - minutes - Math.floorMod(now / 60_000, 1_440L) + 720, 1_440L) - 720 + later
        TimeZone.setDefault(TimeZone.getTimeZone("GMT%s%02d:%02d".format(if (offset < 0) "-" else "+", abs(offset) / 60, abs(offset) % 60)))
    }

    private fun inPlace(owner: Any, name: String, value: Any?) {
        val field = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
        val before = field.get(owner)
        field.set(owner, value)
        putBack += { field.set(owner, before) }
    }

    private fun waitFor(what: String, met: () -> Boolean) = compose.waitUntil(what, 30_000) {
        // Now, not by Compose's own message on the main thread, which an earlier test's end can lose for good.
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
        met()
    }

    private fun <T> assertSoon(what: String, expected: T, now: () -> T) {
        val end = System.nanoTime() + 10_000_000_000
        while (now() != expected && System.nanoTime() < end) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
        }
        assertEquals(what, expected, now())
    }

    /** A second for whatever still runs; three looks with the app stopped, as Compose then waits 2 seconds in each for a screen. */
    private fun settle() = repeat(if (compose.activityRule.scenario.state == Lifecycle.State.CREATED) 3 else 50) {
        Thread.sleep(20)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private var plays = 0L

    /** [song] starts and plays until [to], through the app's play counter. */
    private fun play(song: Song, to: Long) {
        val counter = StatsGraph.counter(compose.activity)
        counter.onEvent(PlayEvent.Started(++plays, song.ref, clock, song.durationMs, PlayStart(StartedBy.PICKED, SourceKind.SUGGESTIONS, false, null)))
        counter.onEvent(PlayEvent.Position(plays, song.ref, clock, 0, playing = true))
        clock += to
        counter.onEvent(PlayEvent.Position(plays, song.ref, clock, to, playing = true))
    }

    /** [song] plays until [to], and the log has it. */
    private fun playLogged(song: Song, to: Long) {
        val written = StatsGraph.counter(compose.activity).written
        val before = written.value
        play(song, to)
        waitFor("the play written") { written.value > before }
        settle()
    }

    /** [song], which plays, ends at [at]. */
    private fun end(song: Song, at: Long, how: PlayEnd) = StatsGraph.counter(compose.activity).onEvent(PlayEvent.Ended(plays, song.ref, clock, at, how))

    /** Today's For you, or the list kept in [name], with a line for [quiet], a rediscovery; the file as it then is. */
    private fun quietNotPlayedSince(name: String = "for-you.json"): String = File(folder.root, name).run {
        writeText(readText().replace(""""${quiet.path}","bucket":"DISCOVER"""", """"${quiet.path}","bucket":"REDISCOVER","why":${Reason.NotSince(now - 20 * DAY).kept()}"""))
        readText()
    }

    private fun linesShown() = waitFor("the lines") { heard(quiet)?.contains(NOT_SINCE) == true && heard(said)?.endsWith(", $newFrom") == true }

    /** The two songs' titles from the top. */
    private fun rows(): List<String> = listOf(said, quiet).mapNotNull { song -> compose.onAllNodes(row(song)).fetchSemanticsNodes().firstOrNull()?.let { song.title to it.boundsInRoot.top } }.sortedBy { it.second }.map { it.first }

    private fun showReasons(on: Boolean) {
        change { it.copy(showReasons = on) }
        compose.waitForIdle()
    }

    /** What TalkBack hears of [song]'s row; null while it is not there. */
    private fun heard(song: Song): String? = compose.onAllNodes(row(song)).fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    private fun row(song: Song) = SemanticsMatcher("${song.title}'s row") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.startsWith("${song.title}, ") == true }

    /** The words drawn in [song]'s row, and how tall it is. */
    private fun drawn(song: Song): Pair<List<String>, Int> {
        val whole = compose.onNode(row(song)).fetchSemanticsNode()
        val words = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.boundsInRoot.center.y in whole.boundsInRoot.top..whole.boundsInRoot.bottom }.map { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } }
        return words to whole.size.height
    }

    /** On the page shown: [said]'s line is [words] and [quiet] has none, no taller than a row is with Show reasons off. */
    private fun assertLines(words: String) {
        waitFor("the line") { heard(said)?.endsWith(", $words") == true && heard(quiet) != null }
        assertEquals(heard(quiet), heard(said)!!.removeSuffix(", $words").replace(said.title, quiet.title).replace(said.artist!!, quiet.artist!!))
        val (with, tall) = drawn(said)
        val (without, short) = drawn(quiet)
        assertTrue(with.toString(), words in with)
        assertEquals(with.size - 1, without.size)
        assertTrue(without.toString(), without.none { it.isBlank() })
        showReasons(false)
        waitFor("no line") { heard(said)?.endsWith(words) == false }
        assertEquals("both rows without lines", listOf(short, short), listOf(drawn(said).second, drawn(quiet).second))
        assertTrue("$tall over $short", tall > short)
        showReasons(true)
        waitFor("the line again") { heard(said)?.endsWith(words) == true }
    }

    /** Why this? of [song], from its row's "⋯". */
    private fun why(song: Song, more: String) {
        compose.onNodeWithContentDescription(sharedWords(more, song.title)).performClick()
        compose.waitForIdle()
        waitFor("Why this? offered") { compose.onAllNodesWithText(sharedWords("suggest_why")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(sharedWords("suggest_why")).performScrollTo().performClick()
        compose.waitForIdle()
        waitFor("the mix read") { compose.onAllNodesWithText(text(R.string.suggest_why_counted)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun nodes(words: String) = compose.onAllNodes(SemanticsMatcher("says $words") { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == words } == true }, useUnmergedTree = true)

    /** Why this? of [said] says [words], as its row does. */
    private fun assertSheetSays(words: String, more: String = "lib_more_for") {
        val before = nodes(words).fetchSemanticsNodes().size
        why(said, more)
        waitFor("the reason") { nodes(words).fetchSemanticsNodes().size == before + 1 }
        nodes(text(R.string.suggest_why_nothing)).assertCountEquals(0)
    }

    private fun assertSheetSaysNothingStoodOut(more: String = "lib_more_for", song: Song = quiet) {
        why(song, more)
        waitFor("nothing stood out") { nodes("KJB has no clear reason to show for this one.").fetchSemanticsNodes().size == 1 }
    }

    private fun page(page: Page.SuggestionPages) = compose.setContent { Shell { SuggestionPage(page) } }

    private val newFrom get() = text(R.string.suggest_reason_new_from, "Kestrel")

    @Test
    fun forYouSaysWhyUnderASongAndTheSameInItsSheet() {
        page(Page.ForYou)
        assertLines(newFrom)
        assertSheetSays(newFrom)
    }

    @Test
    fun forYouHasNoLineForASongNothingStoodOutForAndItsSheetSaysSo() {
        page(Page.ForYou)
        waitFor("the page") { heard(quiet) != null }
        assertSheetSaysNothingStoodOut()
    }

    @Test
    fun aSongPlayedThroughWhileForYouIsOpenLosesItsUntrueLineInItsRowAndItsSheet() = assertLineGoes(quiet.durationMs, PlayEnd.FINISHED)

    /** Within a minute of the taste, which is not built again yet, and with nothing played after. */
    @Test
    fun aSongLeftAfter40SecondsWhileForYouIsOpenLosesItsUntrueLineAtOnce() = assertLineGoes(40_000, PlayEnd.NEXT)

    private fun assertLineGoes(at: Long, how: PlayEnd) {
        val kept = quietNotPlayedSince()
        page(Page.ForYou)
        linesShown()
        val (quietBefore, saidBefore, order) = Triple(heard(quiet)!!, heard(said), rows())

        play(quiet, at)
        end(quiet, at, how)

        assertSoon("its row", quietBefore.substringBefore(NOT_SINCE)) { heard(quiet) }
        assertEquals("the other row", saidBefore, heard(said))
        assertEquals(order, rows())
        assertEquals("the list", kept, File(folder.root, "for-you.json").readText())
        assertSheetSaysNothingStoodOut()
    }

    @Test
    fun aSongSkippedEarlyWhileForYouIsOpenIsNoLongerHeardToTheEndEveryTime() {
        saidHeardToEnd("for-you.json")
        page(Page.ForYou)
        assertSoon("its row", 1, ::toEndLines)
        val before = heard(said)!!

        play(said, 3_000)
        end(said, 3_000, PlayEnd.NEXT)

        assertSoon("its row", before.removeSuffix(", " + text(R.string.suggest_reason_heard_to_end))) { heard(said) }
        assertSheetSaysNothingStoodOut(song = said)
    }

    @Test
    fun aLineOfForYouStaysWhileItsSongPlaysAndNewFromStaysAllDay() {
        quietNotPlayedSince()
        page(Page.ForYou)
        linesShown()
        val (quietBefore, saidBefore) = heard(quiet)!! to heard(said)
        settle()
        val asked = reads.get()

        playLogged(quiet, to = 130_000)
        assertEquals("reads while it plays", asked, reads.get())
        assertEquals("while it plays", quietBefore, heard(quiet))
        end(quiet, 130_000, PlayEnd.NEXT)
        assertSoon("once it was heard", quietBefore.substringBefore(NOT_SINCE)) { heard(quiet) }

        playLogged(said, to = 130_000)
        assertEquals("while the other plays", saidBefore, heard(said))
        end(said, 130_000, PlayEnd.NEXT)
        settle()
        assertEquals("once the other was heard", saidBefore, heard(said))
        assertSheetSays(newFrom)
    }

    @Test
    fun forYouOpenPastMidnightKeepsItsListAndDateAndHasTheNewDaysOnceTheAppIsBack() {
        val kept = quietNotPlayedSince()
        val file = File(folder.root, "for-you.json")
        page(Page.ForYou)
        linesShown()
        assertEquals("today's", 1, dated(clock))
        clock += DAY

        play(quiet, quiet.durationMs)
        end(quiet, quiet.durationMs, PlayEnd.FINISHED)
        assertSoon("its untrue line gone", false) { heard(quiet)?.contains(NOT_SINCE) }
        settle()
        assertEquals("a play ended", kept, file.readText())
        assertEquals("the list's day, not the clock's", 0, dated(clock))

        awayAndBack()
        waitFor("the new day's list") { file.readText().startsWith("""{"day":"${dayOf(clock)}"""") }
        waitFor("its date") { dated(clock) == 1 }
        assertNull("the song just played", heard(quiet))
    }

    private fun dayOf(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()

    /** How many lines of the page begin with the date [at] falls on. */
    private fun dated(at: Long): Int {
        val date = DateUtils.formatDateTime(compose.activity, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY)
        return compose.onAllNodes(SemanticsMatcher("the date's line") { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith(date) } == true }, useUnmergedTree = true).fetchSemanticsNodes().size
    }

    @Test
    fun forYouIsNotReadWhileTheAppIsStoppedAndOnceWhenItIsBackWithTheSameSongsUntilTheDayTurns() {
        assertNotReadWhileStopped(Page.ForYou, "for-you.json")
        val (kept, asked) = forYouFile.readText() to reads.get()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        clock += DAY
        play(quiet, quiet.durationMs)
        end(quiet, quiet.durationMs, PlayEnd.FINISHED)
        settle()
        assertEquals("the day turned while stopped", asked, reads.get())
        assertEquals("nothing made while stopped", kept, forYouFile.readText())
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor("the new day's list, once back") { forYouFile.readText().startsWith("""{"day":"${dayOf(clock)}"""") }
    }

    @Test
    fun theWeeklyMixIsNotReadWhileTheAppIsStoppedAndOnceWhenItIsBackWithTheSameSongs() = assertNotReadWhileStopped(Page.WeeklyMix, "weekly-mix.json")

    private fun assertNotReadWhileStopped(page: Page.SuggestionPages, name: String) {
        val kept = quietNotPlayedSince(name)
        page(page)
        linesShown()
        settle()
        val (before, order, asked) = Triple(heard(quiet)!!, rows(), reads.get())
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)

        play(quiet, quiet.durationMs)
        end(quiet, quiet.durationMs, PlayEnd.FINISHED)
        settle()

        assertEquals("the play logged", PlayEnd.FINISHED, log.plays.last { it.song.path == quiet.path }.end?.how)
        assertEquals("reads while stopped", asked, reads.get())

        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertSoon("its row", before.substringBefore(NOT_SINCE)) { heard(quiet) }
        settle()
        assertEquals("reads once back", asked + 1, reads.get())
        assertEquals(order, rows())
        assertEquals("the list", kept, File(folder.root, name).readText())
    }

    @Test
    fun aSongThatEndsWhileForYouIsClosedHasLostItsLineWhenItOpensAgain() = assertNotMissedWhileClosed(Page.ForYou, "for-you.json")

    @Test
    fun aSongThatEndsWhileTheWeeklyMixIsClosedHasLostItsLineWhenItOpensAgain() = assertNotMissedWhileClosed(Page.WeeklyMix, "weekly-mix.json")

    private fun assertNotMissedWhileClosed(page: Page.SuggestionPages, name: String) {
        quietNotPlayedSince(name)
        var open by mutableStateOf(true)
        compose.setContent { Shell { if (open) SuggestionPage(page) } }
        linesShown()
        val before = heard(quiet)!!
        open = false
        settle()
        val asked = reads.get()

        play(quiet, quiet.durationMs)
        end(quiet, quiet.durationMs, PlayEnd.FINISHED)
        settle()
        assertEquals("reads while closed", asked, reads.get())

        open = true
        assertSoon("its row", before.substringBefore(NOT_SINCE)) { heard(quiet) }
    }

    @Test
    fun aSongThatEndsWhileForYouIsFirstReadStillLosesItsLine() = assertNotMissedInTheFirstRead(Page.ForYou, "for-you.json")

    @Test
    fun aSongThatEndsWhileTheWeeklyMixIsFirstReadStillLosesItsLine() = assertNotMissedInTheFirstRead(Page.WeeklyMix, "weekly-mix.json")

    private fun assertNotMissedInTheFirstRead(page: Page.SuggestionPages, name: String) {
        quietNotPlayedSince(name)
        val read = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        onceRead = {
            read.countDown()
            goOn.await(30, TimeUnit.SECONDS)
        }
        page(page)
        waitFor("the log read") { read.count == 0L }

        play(quiet, quiet.durationMs)
        end(quiet, quiet.durationMs, PlayEnd.FINISHED)
        settle()
        assertEquals("the play logged", PlayEnd.FINISHED, log.plays.last { it.song.path == quiet.path }.end?.how)
        goOn.countDown()

        assertSoon("its row without the line", false) { heard(quiet)?.contains(NOT_SINCE) }
    }

    @Test
    fun aSongThatEndsWithForYouOpenBuildsNoTaste() = assertNoTasteBuilt(Page.ForYou, "for-you.json")

    @Test
    fun aSongThatEndsWithTheWeeklyMixOpenBuildsNoTaste() = assertNoTasteBuilt(Page.WeeklyMix, "weekly-mix.json")

    /** Two minutes on, so a taste would be built again. */
    private fun assertNoTasteBuilt(page: Page.SuggestionPages, name: String) {
        quietNotPlayedSince(name)
        page(page)
        linesShown()
        val before = heard(quiet)!!
        play(quiet, to = 130_000)
        end(quiet, 130_000, PlayEnd.NEXT)
        assertSoon("its row", before.substringBefore(NOT_SINCE)) { heard(quiet) }
        settle()
        assertEquals("tastes built", 0, tastes.get())
    }

    @Test
    fun aSongOfTheWeeklyMixPlayedWithLibraryOpenIsCountedAsItEndsAndNothingIsReadBefore() {
        // Made yesterday: on its own day the card says how many songs are new.
        val yesterday = LocalDate.now().minusDays(1)
        runBlocking { Lyrify.settings(compose.activity).update { it.copy(suggestions = it.suggestions.copy(weeklyDay = yesterday.dayOfWeek.toKotlinDayOfWeek())) } }
        File(folder.root, "weekly-mix.json").run { writeText(readText().replace(Regex(""""day":"[^"]*""""), """"day":"$yesterday"""")) }
        fun cards(line: String) = compose.onAllNodes(SemanticsMatcher("a card with $line") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { line in it } == true }).fetchSemanticsNodes().size
        compose.setContent { Shell { rememberLibraryUi()?.let { BuiltForYouShelf(it) } } }
        waitFor("the card") { cards("0 of 2 played") == 1 }
        settle()
        val asked = reads.get()

        playLogged(quiet, to = 130_000)
        assertEquals("reads while it plays", asked, reads.get())
        end(quiet, 130_000, PlayEnd.NEXT)
        assertSoon("counted", 1) { cards("1 of 2 played") }
        settle()
        assertEquals("a read for each of the two lists", asked + 2, reads.get())
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun forYouOnANarrowPhone() {
        page(Page.ForYou)
        assertLines(newFrom)
        assertSheetSaysNothingStoodOut()
    }

    @Test
    fun withShowReasonsOffTheSheetStillSaysWhy() {
        page(Page.ForYou)
        showReasons(false)
        waitFor("the page") { heard(said) != null }
        nodes(newFrom).assertCountEquals(0)
        why(said, "lib_more_for")
        waitFor("the reason") { nodes(newFrom).fetchSemanticsNodes().size == 1 }
    }

    @Test
    fun theWeeklyMixSaysWhyUnderASongAndTheSameInItsSheet() {
        page(Page.WeeklyMix)
        assertLines(newFrom)
        assertSheetSays(newFrom)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun theWeeklyMixOnANarrowPhone() {
        page(Page.WeeklyMix)
        assertLines(newFrom)
        assertSheetSaysNothingStoodOut()
    }

    @Test
    fun moreLikeThisSaysTheGenreForOneAndNothingForOneThatThreeThingsBrought() {
        page(Page.MoreLike(SeedKind.SONG, seed.path))
        assertLines("Indie folk")
        assertSheetSaysNothingStoodOut()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun moreLikeThisOnANarrowPhone() {
        page(Page.MoreLike(SeedKind.SONG, seed.path))
        assertLines("Indie folk")
        assertSheetSays("Indie folk")
    }

    @Test
    fun aSongThatRestsAfterASkipHasNoWordOfItInItsRowOrItsSheet() = assertNoWordOfSkips(listOf(now - DAY / 2)) { taste -> !taste.heldOut && taste.restsUntil > clock }

    @Test
    fun aSongLeftOutAfterSkipsOnAFewDaysHasNoWordOfItInItsRowOrItsSheet() = assertNoWordOfSkips((3 downTo 1).map { now - it * DAY }) { it.heldOut }

    /** [said]'s Why this? from its row, before it was skipped at [skips] and once they [hold] it back: the same lines in the same places, none about skips. */
    private fun assertNoWordOfSkips(skips: List<Long>, hold: (SongTaste) -> Boolean) {
        var opened by mutableStateOf("a plain song")
        compose.setContent { Shell { key(opened) { SuggestionPage(Page.ForYou) } } }
        val suggestions = SuggestionsGraph.suggestions(compose.activity)
        val plain = sheetsLines()
        opened = "a skipped song"
        log.plays += skips.map { LoggedPlay(said.ref, it, 3_000, false, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.NEXT, 3_000)) }
        clock += 120_000
        assertTrue("the skips hold it back", hold(done { suggestions.taste() }!!.songs.getValue(said.path)))
        val skipped = sheetsLines()
        val aboutSkips = listOf("a plain song" to plain, "a skipped song" to skipped).map { (song, lines) -> song to lines.map { it.first }.filter { "skip" in it.lowercase() } }.filter { it.second.isNotEmpty() }
        assertEquals("lines about skips", emptyList<Pair<String, List<String>>>(), aboutSkips)
        assertEquals("the lines and where each is under the first", plain, skipped)
    }

    /** The lines of [said]'s row and of its Why this?, once it is read whole, and how far each of the sheet's is under the first. */
    private fun sheetsLines(): List<Pair<String, Float>> {
        settle()
        waitFor("the row") { heard(said)?.endsWith(", $newFrom") == true }
        val row = heard(said)!!
        why(said, "lib_more_for")
        fun lines() = compose.onNodeWithText(text(R.string.suggest_why_counted), useUnmergedTree = true).fetchSemanticsNode().root.let { sheet ->
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().filter { it.root == sheet }
        }.map { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } to node.positionInRoot.y }
        waitFor("the reason and the mix's share") { lines().map { it.first }.let { shown -> newFrom in shown && shown.any { it.startsWith("About 1 suggestion in ") } } }
        settle()
        return listOf(row to 0f) + lines().let { shown -> shown.map { (words, y) -> words to y - shown.first().second } }
    }

    @Test
    fun thePlayersWhyThisSaysTheSameForASongOfAListOfSuggestions() {
        for ((key, kind) in listOf("for-you" to newFrom, "weekly-mix" to newFrom, "more-like SONG TOGETHER,ARTIST,GENRE,YEARS ${seed.path}" to "Indie folk")) {
            shownIn = QueueSource(SourceKind.SUGGESTIONS, key, "Made up")
            if (key == "for-you") compose.setContent { Shell { shownIn?.let { source -> key(source.key) { PlayersWhy(source, said) } } } }
            waitFor("$key's reason") { nodes(kind).fetchSemanticsNodes().size == 1 }
            nodes(text(R.string.suggest_why_nothing)).assertCountEquals(0)
        }
    }

    /** Add to > New queue from each list: the queue's key is the list's and one of its own after it. */
    @Test
    fun aNewQueueMadeFromAListOfSuggestionsSaysTheSameInThePlayer() {
        val core = PlayerGraph.core(compose.activity)
        waitFor("the queues read") { core.ready.value }
        compose.setContent { Shell { shownIn?.let { source -> key(source.key) { PlayersWhy(source, said) } } } }
        for ((key, line) in listOf("for-you" to newFrom, "weekly-mix" to newFrom, "more-like SONG TOGETHER,ARTIST,GENRE,YEARS ${seed.path}" to "Indie folk")) {
            compose.runOnUiThread { PlayerGraph.connection(compose.activity).newQueue("Wren's", listOf(said.ref, quiet.ref), QueueSource(SourceKind.SUGGESTIONS, key, "Made up")) }
            shownIn = core.book.value.run { queue(saved.first())!! }.source
            assertTrue(shownIn!!.key, shownIn!!.key.matches(Regex(Regex.escape(key) + "#q\\d+")))
            waitFor("the sheet read for $key") { (nodes(line).fetchSemanticsNodes() + nodes(text(R.string.suggest_why_nothing)).fetchSemanticsNodes()).size == 1 }
            nodes(line).assertCountEquals(1)
        }
    }

    @Test
    fun moreLikeThisSaysASongShuffledAfterItOnceWasPlayedWithItNotOften() {
        log.plays += LoggedPlay(said.ref, log.plays.last().startedAt + seed.durationMs, said.durationMs, true, PlayStart(StartedBy.AUTO, SourceKind.SONGS, true, null), 180, PlayEnded(PlayEnd.FINISHED, said.durationMs))
        page(Page.MoreLike(SeedKind.SONG, seed.path))
        assertLines("You played the two together")
        assertSheetSays("You played the two together")
    }

    /** Two things brought [quiet] with the genre and one without it, so only the row's own parts say which reason it had. */
    @Test
    fun moreLikeThisWithAPartTurnedOffSaysTheSameInThePlayer() {
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        compose.setContent { Shell { shownIn?.let { source -> PlayersWhy(source, quiet) } ?: SuggestionPage(Page.MoreLike(SeedKind.SONG, seed.path)) } }
        waitFor("the page") { heard(said) != null && heard(quiet) != null }
        val likes = listOf(R.string.suggest_reason_like_artist, R.string.suggest_like_title).map { text(it, "Mira Solen") }
        assertTrue(heard(quiet), likes.none { heard(quiet)!!.endsWith(it) })
        compose.onNode(SemanticsMatcher("the genre's chip") { it.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox && it.config.getOrNull(SemanticsProperties.Text)?.any { words -> words.text == "Indie folk" } == true }).performClick()
        waitFor("the list without the genre") { heard(said) == null && heard(quiet) != null }
        val line = likes.single { heard(quiet)!!.endsWith(", $it") }
        val core = PlayerGraph.core(compose.activity)
        waitFor("the queues read") { core.ready.value }
        // The header holds its Play twice, with its word and without; the first is the one shown.
        compose.onAllNodes(hasContentDescription(sharedWords("lib_play"))).onFirst().performClick()
        waitFor("the list plays") { core.book.value.current?.source?.kind == SourceKind.SUGGESTIONS }
        shownIn = core.book.value.current!!.source
        waitFor("the row's own reason in the player") { nodes(line).fetchSemanticsNodes().size == 1 }
    }

    /** 4.7.0 did not keep which parts were on. */
    @Test
    fun moreLikeThisPlayedBefore471HasNoClearReasonInThePlayer() {
        shownIn = QueueSource(SourceKind.SUGGESTIONS, "more-like SONG ${seed.path}", "Made up")
        compose.setContent { Shell { shownIn?.let { source -> PlayersWhy(source, said) } } }
        waitFor("no clear reason") { nodes("KJB has no clear reason to show for this one.").fetchSemanticsNodes().size == 1 }
    }

    @Test
    fun aSuggestedSongInAQueueOf470HasNoClearReasonAndNoLine() {
        upNext(Suggested.AUTOPLAY, id = "a queue of 4.7.0")
        waitFor("the rows") { heard(said) != null }
        assertTrue(heard(said), heard(said)!!.replace(said.title, quiet.title).replace(said.artist!!, quiet.artist!!) == heard(quiet))
        assertSheetSaysNothingStoodOut("queue_song_more", song = said)
    }

    /** A queue of yesterday's For you or last week's mix, still playing: a look at a song never makes the new list. */
    @Test
    fun thePlayersWhyThisReadsTheListKeptLastAndNeverMakesTheNewOne() = runBlocking {
        val library = (LibraryGraph.repository(compose.activity).state.value as LibraryState.Ready).library
        val suggestions = SuggestionsGraph.suggestions(compose.activity)
        for ((key, name) in listOf("for-you" to "for-you.json", "weekly-mix" to "weekly-mix.json")) {
            val file = File(folder.root, name)
            val old = file.readText().replace(Regex(""""day":"[^"]*""""), """"day":"${LocalDate.now().minusDays(8)}"""")
            file.writeText(old)
            val source = QueueSource(SourceKind.SUGGESTIONS, key, "Made up")
            assertEquals(key, Reason.NewFrom("Kestrel"), suggestions.listReason(source, library, said.path))
            assertNull(key, suggestions.listReason(source, library, quiet.path))
            assertNull("$key: a song not in it", suggestions.listReason(source, library, seed.path))
            assertEquals("$key as it was", old, file.readText())
            assertTrue(file.delete())
            assertNull("$key: none kept", suggestions.listReason(source, library, said.path))
            assertFalse("$key: none made", file.exists())
        }
    }

    private var shownIn by mutableStateOf<QueueSource?>(null)

    /** Why this? as the player's chips open it for [said], a song of the list [source] plays. */
    @Composable
    private fun PlayersWhy(source: QueueSource, said: Song) {
        val item = QueueItem(1, said.ref, sourceIndex = 0)
        val queue = Queue("made-up queue", source, listOf(item))
        val why = rememberWhyThis(PlayerUi(QueueBook(listOf(queue), queue.id), queue, item, said, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null))
        LaunchedEffect(Unit) { why.open() }
    }

    /** Up next with [seed] playing, then [said] and [quiet] put in by [by], in queue [id]. */
    private fun upNext(by: Suggested, id: String = "made-up queue") {
        val core = PlayerGraph.core(compose.activity)
        waitFor("the queues read") { core.ready.value }
        val items = listOf(QueueItem(1, seed.ref), QueueItem(2, said.ref, suggested = by), QueueItem(3, quiet.ref, suggested = by))
        compose.runOnUiThread { core.change { QueueBook(queues = listOf(Queue(id, QueueSource(SourceKind.SONGS, "made-up", "Made up"), items)), currentId = id, nextUid = 4) } }
        compose.setContent { Shell { OneQueuePage(id) } }
        waitFor("the rows") { heard(quiet) != null }
    }

    // For you during the day

    /** The app left, [away], and opened again: the next look. */
    private fun awayAndBack(away: () -> Unit = {}) {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        away()
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    private val forYouFile get() = File(folder.root, "for-you.json")

    /** When the list kept now was made, once the screen has done what it was asked. */
    private fun madeAt(): Long? {
        Snapshot.sendApplyNotifications()
        compose.waitForIdle()
        return Regex(""""at":(\d+)""").find(forYouFile.readText())?.groupValues?.get(1)?.toLong()
    }

    /** The paths of the list kept now. */
    private fun listed(): List<String> = Regex(""""path":"([^"]+)"""").findAll(forYouFile.readText().substringBefore(""""before"""")).map { it.groupValues[1] }.toList()

    private val more = (1..40).map { made("Low Tide $it", artist = "Odile Marsh $it", genre = null) }

    /** On a phone of 43 songs, For you made two hours ago of [said], [quiet] and 18 more, looked at once since KJB started; and [since] plays since. */
    private fun forYouOfTwoHoursAgo(since: Int = 20) {
        source.result = SongsRead.Songs(listOf(seed, said, quiet) + more)
        LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        waitFor("the longer library read") { (LibraryGraph.repository(compose.activity).state.value as? LibraryState.Ready)?.library?.songs?.size == 43 }
        val old = more.take(18).joinToString("") { ""","path":"${it.path}","bucket":"DISCOVER"}""".replaceFirst(",", ",{") }
        forYouFile.writeText(
            """{"day":"${LocalDate.now()}","said":true,"at":${now - 7_200_000},"by":"MIX","songs":[{"path":"${said.path}","bucket":"DISCOVER","why":{"type":"new_from","artist":"Kestrel"}},{"path":"${quiet.path}","bucket":"DISCOVER"}$old]}""",
        )
        runBlocking { SuggestionsGraph.suggestions(compose.activity).forYou() }
        assertEquals(now - 7_200_000, madeAt())
        hear(since, from = now - 3_600_000)
    }

    private fun hear(plays: Int, from: Long) {
        log.plays += List(plays) { LoggedPlay(seed.ref, from + it * 60_000L, seed.durationMs, true, PlayStart(StartedBy.AUTO, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, seed.durationMs)) }
    }

    /** [songs] songs heard whole one after the other, through the app's play counter. */
    private fun playThrough(songs: Int) {
        playToTheEnd(songs)
        settle()
    }

    private fun playToTheEnd(songs: Int) {
        val all = log.plays.size + songs
        repeat(songs) {
            play(seed, seed.durationMs)
            end(seed, seed.durationMs, PlayEnd.FINISHED)
        }
        waitFor("the plays logged") { log.plays.size == all && log.plays.last().end != null }
    }

    /** Library's card (it stays there behind the other tabs) and Insights' row. */
    @Test
    fun theCardAndInsightsRowHaveANewListWhenTheAppComesBackNotWhileTheyAreOnScreen() {
        forYouOfTwoHoursAgo()
        var card by mutableStateOf(true)
        compose.setContent { Shell { if (card) rememberLibraryUi()?.let { BuiltForYouShelf(it) } else ForYouInsights() } }
        waitFor("the card's first look") { madeAt() == now }
        for (where in listOf("Library's card", "Insights' row")) {
            val before = madeAt()
            playThrough(25)
            assertEquals("$where, on screen", before, madeAt())
            awayAndBack {
                playThrough(1)
                assertEquals("$where, the app stopped", before, madeAt())
            }
            waitFor("$where, the app back") { madeAt() == clock }
            card = false
            waitFor("Insights' row") { compose.onAllNodes(SemanticsMatcher("the row") { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text(R.string.suggest_for_you) } == true }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    /** Library's card goes with its Play until tomorrow, a new list or not. */
    @Test
    fun theCardAndInsightsPlayTheirListByItsTimeAndThePlayedCardStaysAwayAlsoFromANewList() {
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        forYouOfTwoHoursAgo(since = 0)
        val core = PlayerGraph.core(compose.activity)
        waitFor("the queues read") { core.ready.value }
        var card by mutableStateOf(true)
        compose.setContent { Shell { if (card) rememberLibraryUi()?.let { BuiltForYouShelf(it) } else ForYouInsights() } }
        waitFor("the card") { compose.onAllNodes(tile).fetchSemanticsNodes().size == 1 }
        playTheCard()
        assertEquals("the card's", "for-you ${now - 7_200_000}", core.book.value.current!!.source.key)
        waitFor("the card gone") { compose.onAllNodes(tile).fetchSemanticsNodes().isEmpty() }

        compose.runOnUiThread { core.change { QueueBook() } }
        clock += 7_200_000
        hear(20, from = clock - 3_600_000)
        awayAndBack()
        settle()
        compose.onAllNodes(tile).assertCountEquals(0)

        card = false
        waitFor("a new list") { madeAt() == clock }
        playInsightsRow()
        assertEquals("Insights'", "for-you $clock", core.book.value.current!!.source.key)
        card = true
        settle()
        compose.onAllNodes(tile).assertCountEquals(0)
    }

    private val tile get() = SemanticsMatcher("For you's card") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith(text(R.string.suggest_for_you) + ", ") } == true }
    private val playForYou get() = text(R.string.insights_play_song, text(R.string.suggest_for_you))

    @OptIn(ExperimentalTestApi::class)
    private fun playTheCard() {
        compose.onNode(tile).performCustomAccessibilityActionWithLabel(playForYou)
        waitFor("the card's list plays") { PlayerGraph.core(compose.activity).book.value.current?.source?.kind == SourceKind.SUGGESTIONS }
    }

    private fun playInsightsRow() {
        waitFor("Insights' row") { compose.onAllNodes(hasContentDescription(playForYou)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription(playForYou).performClick()
        waitFor("Insights' list plays") { PlayerGraph.core(compose.activity).book.value.current?.source?.kind == SourceKind.SUGGESTIONS }
    }

    // Library's card and Insights' row stay built under For you's page.

    @Test
    fun libraryCardPlaysTheListItsPageShowedWhenTheSongsWereHeardBeforeAStart() = assertCardPlaysItsPagesList { hear(20, from = now - 3_600_000) }

    @Test
    fun libraryCardPlaysTheListItsPageShowedWhenTheSongsWereSkippedOverLibrary() = assertCardPlaysItsPagesList(::skip20)

    private fun skip20() {
        val all = log.plays.size + 20
        repeat(20) {
            play(seed, 3_000)
            end(seed, 3_000, PlayEnd.NEXT)
        }
        waitFor("the skips logged") { log.plays.size == all && log.plays.last().end?.how == PlayEnd.NEXT }
        settle()
    }

    /** In the app's own shell: the card's first look, [songs], its page opened by a tap, Back, and the card's Play. */
    private fun assertCardPlaysItsPagesList(songs: () -> Unit) {
        cardInItsShell()
        songs()
        assertEquals("on screen", now - 7_200_000, madeAt())
        openItsPage()
        assertEquals("the page's new list", clock, madeAt())
        comeBack(::back)
        assertEquals("no other list", clock, madeAt())
        playTheCard()
        assertEquals("for-you $clock", PlayerGraph.core(compose.activity).book.value.current!!.source.key)
    }

    /** The app's own shell on Library, its card's first look at the list of two hours ago done. */
    private fun cardInItsShell(since: Int = 0) {
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        forYouOfTwoHoursAgo(since)
        waitFor("the queues read") { PlayerGraph.core(compose.activity).ready.value }
        compose.setContent(shell)
        waitFor("the card") { compose.onAllNodes(tile).fetchSemanticsNodes().size == 1 }
        settle()
    }

    /** The card's tap, and its page's first look. */
    private fun openItsPage() {
        val asked = reads.get()
        compose.onNode(tile).performClick()
        waitFor("the page") { reads.get() > asked && compose.onAllNodes(tile).fetchSemanticsNodes().isEmpty() && dated(clock) == 1 }
        settle()
    }

    /** From For you's page by [way], and the first look of what was under it. */
    private fun comeBack(way: () -> Unit) {
        val asked = reads.get()
        way()
        waitFor("the look after Back") { reads.get() > asked && dated(clock) == 0 }
        settle()
    }

    private fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

    /** A back swipe halfway in, then let go of ([back]) or given up. */
    private fun swipe(givenUp: Boolean = false) {
        halfASwipe()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.run { if (givenUp) dispatchOnBackCancelled() else onBackPressed() } }
        if (givenUp) settle()
    }

    private fun halfASwipe() {
        swipeHalfway()
        settle()
    }

    private fun swipeHalfway() {
        compose.runOnUiThread {
            compose.activity.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            compose.activity.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 0.5f, BackEventCompat.EDGE_LEFT))
        }
    }

    /** The ways back from For you's page, all of them one to the person. */
    private val waysBack: Map<String, () -> Unit> get() = mapOf(
        "a button" to ::back,
        "a swipe" to { swipe() },
        "a button after a swipe given up" to {
            swipe(givenUp = true)
            back()
        },
    )

    /** The library read again with [songs]. */
    private fun libraryNow(songs: List<Song>) {
        source.result = SongsRead.Songs(songs)
        source.stampNow = "v1:3"
        source.signals.tryEmit(Unit)
        waitFor("the library read again") { (LibraryGraph.repository(compose.activity).state.value as? LibraryState.Ready)?.library?.songs?.map { it.path }?.toSet() == songs.map { it.path }.toSet() }
        settle()
    }

    /** The phone's date turns, as the clock turns it: 3 minutes left ([dayEndsIn]), and 5 pass. */
    private fun midnight() {
        dayEndsIn(minutes = 3, later = 10)
        compose.mainClock.advanceTimeBy(5 * 60_000)
        settle()
    }

    private fun queue(): Pair<String, List<String>> = PlayerGraph.core(compose.activity).book.value.current!!.let { queue -> queue.source.key to queue.items.map { it.song.path } }

    /** 20 songs heard, one said Not now, one deleted and one downloaded, with the list on screen: two songs go, nothing else. */
    @Test
    fun libraryCardOnScreenLosesTheSongsGoneAndKeepsTheRestInTheirOrder() {
        cardInItsShell()
        val before = listed()
        playThrough(20)
        hold(said)
        libraryNow(listOf(seed, said, quiet) + more.drop(1) + made("Just Down", artist = "Wren", genre = null))
        assertEquals("on screen", now - 7_200_000, madeAt())
        playTheCard()
        assertEquals("for-you ${now - 7_200_000}" to before - said.path - more[0].path, queue())
    }

    @Test
    fun insightsRowOnScreenLosesTheSongsGoneAndKeepsTheRestInTheirOrder() {
        rowInItsLayers()
        val before = listed()
        playThrough(20)
        hold(said)
        settle()
        assertEquals("a Not now", now - 7_200_000, madeAt())
        assertTrue("the song gone", rowsSongs(19))
        libraryNow(listOf(seed, said, quiet) + more.drop(1))
        waitFor("both gone") { rowsSongs(18) }
        assertEquals("on screen", now - 7_200_000, madeAt())
        playInsightsRow()
        assertEquals("for-you ${now - 7_200_000}" to before - said.path - more[0].path, queue())
    }

    private fun rowsSongs(count: Int): Boolean = nodes(compose.activity.resources.getQuantityString(R.plurals.insights_for_you_songs, count, count)).fetchSemanticsNodes().size == 1

    @Test
    fun theLibraryStillBeingReadTakesNoFirstLook() {
        forYouOfTwoHoursAgo()
        val read = CountDownLatch(1)
        val slow = object : LibrarySource by source {
            override fun read() = source.read().also { read.await(20, TimeUnit.SECONDS) }
        }
        LibraryGraph.putRepository(LibraryRepository(slow, flowOf(Settings()), scope))
        compose.setContent { Shell { ForYouInsights() } }
        settle()
        assertEquals("the library being read", now - 7_200_000, madeAt())
        read.countDown()
        waitFor("the first look") { madeAt() == now }
    }

    @Test
    fun aLookWhileThePlaysCouldNotBeReadHasNoListAndTheOneAfterHas() {
        forYouOfTwoHoursAgo(since = 0)
        inPlace(SuggestionsGraph, "suggestions", suggestionsAtAStart())
        log.failing = true
        compose.setContent { Shell { ForYouInsights() } }
        settle()
        compose.onAllNodes(hasContentDescription(playForYou)).assertCountEquals(0)
        log.failing = false
        playThrough(1)
        assertTrue("its list once a play ended", rowsSongs(20))
    }

    @Test
    fun libraryCardOnScreenAtMidnightKeepsItsListAndTheNextLookHasTheNewDays() {
        dayEndsIn(minutes = 3)
        cardInItsShell()
        assertMidnightLeaves("the card") { compose.onAllNodes(tile).assertCountEquals(1) }
    }

    @Test
    fun insightsRowOnScreenAtMidnightKeepsItsListAndTheNextLookHasTheNewDays() {
        dayEndsIn(minutes = 3)
        rowInItsLayers()
        assertMidnightLeaves("the row") { assertTrue(rowsSongs(19)) }
    }

    private fun assertMidnightLeaves(what: String, there: () -> Unit) {
        midnight()
        assertEquals("$what, the date turned", now - 7_200_000, madeAt())
        playThrough(1)
        hold(quiet)
        settle()
        assertEquals("$what, a play and a Not now since", now - 7_200_000, madeAt())
        there()
        awayAndBack()
        waitFor("$what, the app back") { madeAt() == clock }
    }

    /** Hidden till midnight, with Library open then: nobody has its list before them, so it comes back with the new day's. */
    @Test
    fun aHiddenCardComesBackAtMidnightWithTheNewDaysList() {
        dayEndsIn(minutes = 3)
        cardInItsShell()
        val until = System.currentTimeMillis() + 5_000
        change { it.copy(forYouHiddenUntil = until) }
        waitFor("the card hidden") { compose.onAllNodes(tile).fetchSemanticsNodes().isEmpty() }
        dayEndsIn(minutes = 3, later = 10)
        waitFor("its time up") { System.currentTimeMillis() > until }
        compose.mainClock.advanceTimeBy(5 * 60_000)
        waitFor("the card back") { compose.onAllNodes(tile).fetchSemanticsNodes().size == 1 }
        assertEquals(now, madeAt())
    }

    @Test
    fun backFromForYousPageLibraryCardHasThePagesListAndTheNextLookANewOne() {
        cardInItsShell()
        for ((name, way) in waysBack) {
            openItsPage()
            val pages = madeAt()
            playThrough(20)
            comeBack(way)
            assertEquals("$name: back", pages, madeAt())
            awayAndBack()
            waitFor("$name: the next look") { madeAt() == clock }
            settle()
        }
        openItsPage()
        playThrough(20)
        comeBack(::back)
        goTo = Page.Album("made-up")
        waitFor("an album over it") { compose.onAllNodes(tile).fetchSemanticsNodes().isEmpty() }
        settle()
        back()
        waitFor("the next look, back from an album") { madeAt() == clock }
    }

    @Test
    fun backFromForYousPageAfterMidnightLibraryCardHasThePagesListToo() {
        dayEndsIn(minutes = 3)
        cardInItsShell()
        openItsPage()
        midnight()
        back()
        waitFor("the card again") { compose.onAllNodes(tile).fetchSemanticsNodes().size == 1 }
        settle()
        assertEquals("back", now - 7_200_000, madeAt())
        awayAndBack()
        waitFor("the next look") { madeAt() == now }
    }

    @Test
    fun backFromForYousPageInsightsRowHasThePagesListAndTheNextLookANewOne() {
        val nav = rowInItsLayers()
        // On the bar's Insights, and on Insights' page over Library.
        for (over in listOf(DockTab.INSIGHTS, DockTab.LIBRARY)) {
            if (over == DockTab.LIBRARY) {
                compose.runOnUiThread {
                    nav.select(over)
                    nav.open(Page.Listening)
                }
                settle()
            }
            for ((name, way) in waysBack) {
                compose.runOnUiThread { nav.open(Page.ForYou) }
                waitFor("the page") { dated(clock) == 1 }
                settle()
                val pages = madeAt()
                playThrough(20)
                comeBack(way)
                assertEquals("$over, $name: back", pages, madeAt())
                awayAndBack()
                waitFor("$over, $name: the next look") { madeAt() == clock }
                settle()
            }
        }
    }

    /** Its row waits for the stats, here until For you's page is long gone. */
    @Test
    fun backFromForYousPageInsightsOverLibraryHasThePagesListHoweverLongItsStatsTake() {
        var read = CompletableDeferred(Unit)
        inPlace(StatsGraph, "stats", PlayStats(log, library = { (LibraryGraph.repository(compose.activity).state.value as? LibraryState.Ready)?.library }, favourites = { read.await(); emptyList() }))
        val nav = rowInItsLayers { ListeningPage(Page.Listening) }
        hear(20, from = now - 3_600_000)
        compose.runOnUiThread {
            nav.select(DockTab.LIBRARY)
            nav.open(Page.Listening)
        }
        val row = { compose.onAllNodes(hasContentDescription(playForYou)).fetchSemanticsNodes().size == 1 }
        waitFor("the row on Insights' page") { row() && madeAt() == now }
        settle()
        for ((name, way) in waysBack) {
            compose.runOnUiThread { nav.open(Page.ForYou) }
            waitFor("the page") { dated(clock) == 1 }
            settle()
            val pages = madeAt()
            playThrough(20)
            read = CompletableDeferred()
            way()
            waitFor("For you's page gone") { dated(clock) == 0 }
            settle()
            assertFalse("$name: the stats still read", row())
            read.complete(Unit)
            waitFor("$name: the row") { row() }
            settle()
            assertEquals("$name: back", pages, madeAt())
            val cards = compose.onNode(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            cards.performScrollToNode(hasText(text(R.string.insights_private)))
            waitFor("$name: the row off the screen") { !row() }
            cards.performScrollToIndex(0)
            waitFor("$name: the row again") { row() }
            settle()
            assertEquals("$name: the next look, scrolled back to it", clock, madeAt())
        }
    }

    /** The bar's way to another root and back to the card's. */
    private fun libraryBy(tab: DockTab) {
        for (to in listOf(tab, DockTab.LIBRARY)) {
            tabTo = to
            waitFor("$to") { compose.onAllNodes(tile).fetchSemanticsNodes().size == if (to == DockTab.LIBRARY) 1 else 0 }
            settle()
        }
    }

    @Test
    fun aBackSwipeBegunOnLibraryAndGivenUpLeavesItsCardsListAndTheNextLookHasANewOne() {
        dayEndsIn(minutes = 3)
        cardInItsShell()
        libraryBy(DockTab.PLAYLISTS)
        assertASwipeGivenUpLeavesTheList(
            skips = {
                compose.runOnUiThread { PlayerGraph.core(compose.activity).change { QueueBook(queues = listOf(Queue("made-up queue", QueueSource(SourceKind.SONGS, "", "Made up"), listOf(QueueItem(1, seed.ref)))), currentId = "made-up queue") } }
                viewTo = FullScreen.Player
                waitFor("the open player") { viewTo == null && compose.onAllNodes(tile).fetchSemanticsNodes().isEmpty() }
                skip20()
                swipe(givenUp = true)
                back()
                waitFor("the player closed") { compose.onAllNodes(tile).fetchSemanticsNodes().size == 1 }
                settle()
            },
        ) { libraryBy(DockTab.PLAYLISTS) }
    }

    @Test
    fun aBackSwipeBegunOnTheBarsInsightsAndGivenUpLeavesItsRowsListAndTheNextLookHasANewOne() {
        dayEndsIn(minutes = 3)
        val nav = rowInItsLayers()
        val leave = {
            for (to in listOf(DockTab.PLAYLISTS, DockTab.INSIGHTS)) {
                compose.runOnUiThread { nav.select(to) }
                settle()
                assertEquals("$to", if (to == DockTab.INSIGHTS) 1 else 0, compose.onAllNodes(hasContentDescription(playForYou)).fetchSemanticsNodes().size)
            }
        }
        leave()
        assertASwipeGivenUpLeavesTheList(::skip20, leave)
    }

    /** Each thing that brings a new list, then a swipe back to the root shown before, given up; and [leave], which goes there and comes back. */
    private fun assertASwipeGivenUpLeavesTheList(skips: () -> Unit, leave: () -> Unit) {
        val brings = listOf(
            "midnight" to ::midnight,
            "20 songs heard" to { playThrough(20) },
            "20 songs skipped" to skips,
            "another mix" to {
                clock += 60_000
                change { it.copy(adventure = Adventure.DISCOVER) }
                settle()
            },
        )
        val replaced = brings.filter { (what, happens) ->
            val before = madeAt() to listed()
            happens()
            assertEquals("$what, on screen", before, madeAt() to listed())
            swipe(givenUp = true)
            val after = madeAt() to listed()
            leave()
            waitFor("$what: the next look") { madeAt() == clock }
            after != before
        }
        assertEquals("replaced by a swipe given up", emptyList<String>(), replaced.map { it.first })
    }

    @Test
    fun aPhoneTurnedInTheMiddleOfABackSwipeOnLibraryKeepsItsCardsList() {
        cardInItsShell()
        libraryBy(DockTab.PLAYLISTS)
        playThrough(20)
        halfASwipe()
        turn()
        waitFor("the card again") { compose.onAllNodes(tile).fetchSemanticsNodes().size == 1 }
        settle()
        assertEquals("turned", now - 7_200_000, madeAt())
        libraryBy(DockTab.PLAYLISTS)
        assertEquals("the next look", clock, madeAt())
    }

    // Under a back swipe two roots are drawn, here each with a For you: Library's card, and Insights' row.

    @Test
    fun aBackSwipeFromInsightsOverLibraryGivenUpLeavesTheRowItsListWhateverComesAfter() = assertASwipeGivenUpLeavesEachItsList(playForYouRow) { toInsights { goTo = Page.Listening } }

    @Test
    fun aBackSwipeFromInsightsBackFromForYousPageGivenUpLeavesTheRowThePagesList() = assertASwipeGivenUpLeavesEachItsList(playForYouRow) {
        toInsights { goTo = Page.Listening }
        goTo = Page.ForYou
        waitFor("the page") { dated(clock) == 1 }
        settle()
        comeBack(::back)
    }

    @Test
    fun aBackSwipeFromTheBarsInsightsToLibraryGivenUpLeavesTheRowItsListWhateverComesAfter() = assertASwipeGivenUpLeavesEachItsList(playForYouRow) { toInsights { tabTo = DockTab.INSIGHTS } }

    @Test
    fun aBackSwipeFromLibraryToInsightsGivenUpLeavesTheCardItsListWhateverComesAfter() = assertASwipeGivenUpLeavesEachItsList(::playTheCard) {
        toInsights { tabTo = DockTab.INSIGHTS }
        tabTo = DockTab.LIBRARY
        waitFor("Library") { compose.onAllNodes(tile).fetchSemanticsNodes().size == 1 }
        settle()
    }

    /** Insights reads its page from the plays, so its row is there once that is done. */
    private fun toInsights(go: () -> Unit) {
        go()
        waitFor("Insights' row") { compose.onAllNodes(hasContentDescription(playForYou)).fetchSemanticsNodes().size == 1 }
        settle()
    }

    private val playForYouRow = {
        compose.onNodeWithContentDescription(playForYou).performSemanticsAction(SemanticsActions.OnClick)
        waitFor("Insights' list plays") { PlayerGraph.core(compose.activity).book.value.current?.source?.kind == SourceKind.SUGGESTIONS }
    }

    /** There by [go], 20 songs, the swipe given up, which made the other root a new list; then all that asks again, and [play]. */
    private fun assertASwipeGivenUpLeavesEachItsList(play: () -> Unit, go: () -> Unit) {
        insightsInTheShell()
        cardInItsShell()
        go()
        val shown = listed()
        playThrough(20)
        swipe(givenUp = true)
        assertEquals("the other root's first look", clock, madeAt())
        playThrough(1)
        hold(said)
        libraryNow(listOf(seed, said, quiet) + more.drop(1))
        play()
        assertEquals("for-you ${now - 7_200_000}" to shown - said.path - more[0].path, queue())
    }

    /** Insights on the shell's bar and, over it, the made-up plays: 5 more this month, so that its page has cards. */
    private fun insightsInTheShell() {
        insightsOnBar = true
        // The stats read it off the main thread, where the activity can't be asked for.
        val app = compose.activity.application
        inPlace(StatsGraph, "stats", PlayStats(log, library = { (LibraryGraph.repository(app).state.value as? LibraryState.Ready)?.library }))
        hear(5, from = now - 3 * 3_600_000)
    }

    // Whatever is done, in any order: a For you that stayed on screen from one step to the next has the list it had, or that
    // list less some songs. The seeds are taken for steps that draw two lists at once and then change one.

    @Test
    fun aForYouThatStaysOnScreenKeepsItsListThroughSeed267() = assertEachListStaysThroughTheStepsOf(seed = 267)

    @Test
    fun aForYouThatStaysOnScreenKeepsItsListThroughSeed25() = assertEachListStaysThroughTheStepsOf(seed = 25)

    @Test
    fun aForYouThatStaysOnScreenKeepsItsListThroughSeed1() = assertEachListStaysThroughTheStepsOf(seed = 1)

    @Test
    fun aForYouThatStaysOnScreenKeepsItsListThroughSeed329() = assertEachListStaysThroughTheStepsOf(seed = 329)

    @Test
    fun aForYouThatStaysOnScreenKeepsItsListThroughSeed399() = assertEachListStaysThroughTheStepsOf(seed = 399)

    private fun assertEachListStaysThroughTheStepsOf(seed: Int) {
        insightsInTheShell()
        cardInItsShell()
        val begun = System.nanoTime()
        val walked = ArrayList<String>()
        val replaced = try {
            // Only a hang takes this long: a walk takes a second or a few.
            walk(Random(seed), walked) { System.nanoTime() < begun + 120_000_000_000 }
        } catch (e: Throwable) {
            throw AssertionError("seed $seed, after $walked: ${e.message}", e)
        }
        println("For you on screen: seed $seed, ${walked.size} steps in ${(System.nanoTime() - begun) / 1_000_000} ms")
        assertNull("a list on screen replaced, seed $seed, after $walked", replaced)
        assertEquals("the walk cut short, seed $seed, after $walked", WALK, walked.size)
    }

    /** Up to [WALK] steps by [random], put down in [steps], while [goesOn]: what a list on screen was replaced by; null for nothing. */
    private fun walk(random: Random, steps: MutableList<String>, goesOn: () -> Boolean): String? {
        var at = NavState.start(DockTab.LIBRARY)
        var swiping = false
        var songs = true
        var seen = listsShown()
        while (steps.size < WALK && goesOn()) {
            clock += 60_000
            val top = at.pages.lastOrNull()
            val step = listOf(
                6 to "a song ends", 4 to "20 songs", 1 to "midnight", 2 to "another mix", 2 to "a song held out", 1 to "the phone turned",
            ).plus(
                if (swiping) {
                    listOf(2 to "the swipe given up", 1 to "the swipe let go")
                } else {
                    listOf(
                        (if (at.back() != null) 8 else 0) to "a swipe begun", (if (at.back() != null) 2 else 0) to "Back", 3 to "the bar",
                        (if (at.tab != DockTab.INSIGHTS && top != Page.Listening) 5 else 0) to "Insights opened", (if (top != Page.ForYou) 3 else 0) to "For you's page opened",
                        (if (top != album) 1 else 0) to "an album opened", 1 to "KJB left and opened again", (if (at.tab == DockTab.LIBRARY && top == null) 1 else 0) to "another of Library's tabs",
                    )
                },
            ).flatMap { (share, what) -> List(share) { what } }.random(random)
            steps += step
            fun open(page: Page) {
                goTo = page
                at = at.open(page)
            }
            when (step) {
                "a song ends" -> playToTheEnd(1)
                "20 songs" -> {
                    clock += 7_200_000
                    hear(20, from = clock - 3_600_000)
                }
                "midnight" -> clock += DAY
                "another mix" -> random.nextInt(2).let { other -> change { it.copy(adventure = (Adventure.entries - it.adventure)[other]) } }
                "a song held out" -> random.nextInt(20).let { n -> hold(seen.values.firstOrNull()?.songs?.let { it.getOrNull(n % it.size.coerceAtLeast(1)) } ?: more[n].path) }
                "the phone turned" -> {
                    swiping = false
                    turn()
                }
                "a swipe begun" -> {
                    swiping = true
                    swipeHalfway()
                }
                "the swipe given up" -> {
                    swiping = false
                    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
                }
                "the swipe let go", "Back" -> {
                    swiping = false
                    back()
                    at = at.back()!!
                }
                "the bar" -> {
                    val to = (listOf(DockTab.LIBRARY, DockTab.INSIGHTS, DockTab.PLAYLISTS) - at.tab)[random.nextInt(2)]
                    tabTo = to
                    at = at.select(to)
                    if (to == DockTab.LIBRARY && at.pages.isEmpty()) songs = true
                }
                "Insights opened" -> open(Page.Listening)
                "For you's page opened" -> open(Page.ForYou)
                "an album opened" -> open(album)
                "KJB left and opened again" -> awayAndBack()
                "another of Library's tabs" -> {
                    songs = !songs
                    compose.onNodeWithText(sharedWords(if (songs) "library_tab_songs" else "library_tab_albums")).performSemanticsAction(SemanticsActions.OnClick)
                }
            }
            rest()
            if (!swiping && (at.pages.lastOrNull() == Page.Listening || at.tab == DockTab.INSIGHTS && at.pages.isEmpty())) {
                waitFor("Insights' row") { compose.onAllNodes(hasContentDescription(playForYou)).fetchSemanticsNodes().isNotEmpty() }
                rest()
            }
            val before = seen
            seen = listsShown()
            for ((node, list) in seen) {
                // A turned phone has everything drawn anew, by the list there was or the newest.
                val had = when (step) {
                    "KJB left and opened again" -> null
                    "the phone turned" -> before.values.firstOrNull { it.reader == list.reader && list.key != "for-you ${madeAt()}" }
                    else -> before[node]
                } ?: continue
                if (list.key != had.key || list.songs != had.songs.filter { it in list.songs }) return "${list.reader} had ${had.key} ${had.songs}, now ${list.key} ${list.songs}"
            }
        }
        return null
    }

    private val album = Page.Album("made-up")

    /** A For you on screen: the words of what plays it, and the queue's key and songs its Play starts. */
    private data class Listed(val reader: String, val key: String, val songs: List<String>)

    /** Each For you on screen, if only in part, by the node of its Play, which is pressed to say what it would play ([asked]). */
    private fun listsShown(): Map<Int, Listed> {
        val plays = compose.onAllNodes(tile or hasContentDescription(playForYou) or hasContentDescription(sharedWords("lib_play"))).fetchSemanticsNodes().filter { !it.boundsInRoot.isEmpty }
        val lists = LinkedHashMap<Int, Listed>()
        compose.runOnUiThread {
            for (node in plays) {
                val asks = ArrayList<Pair<String, List<String>>>()
                asked = asks
                val ofTheCard = node.config.getOrNull(SemanticsActions.CustomActions)?.firstOrNull { it.label == playForYou }
                if (ofTheCard != null) ofTheCard.action() else node.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                asked = null
                asks.firstOrNull { (key) -> key.startsWith("for-you") }?.let { (key, songs) -> lists[node.id] = Listed(node.config[SemanticsProperties.ContentDescription].first(), key, songs) }
            }
        }
        return lists
    }

    /** Until every look at For you asked for is over and on screen: an ask made after them is answered after them. */
    private fun rest() {
        val suggestions = SuggestionsGraph.suggestions(compose.activity)
        var quiet = 0
        repeat(200) {
            if (quiet == 3) return
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            val asks = reads.get()
            done { suggestions.keptReason(weekly = false, path = "", at = 0) }
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            quiet = if (reads.get() == asks + 1) quiet + 1 else 0
        }
        error("For you is looked at without end")
    }

    @Test
    fun behindLibrarysOtherTabsTheCardIsNotReadAndItsLookWaitsForSongs() {
        cardInItsShell()
        val reading = { reads.get().let { asked -> playThrough(1); reads.get() - asked } }
        val onSongs = reading()
        compose.onNodeWithText(sharedWords("library_tab_albums")).performClick()
        settle()
        compose.onNodeWithText(sharedWords("library_tab_albums")).assertIsSelected()
        assertEquals("all but the card's", onSongs - 1, reading())
        playThrough(20)
        awayAndBack()
        settle()
        assertEquals("the app back on Albums", now - 7_200_000, madeAt())
        compose.onNodeWithText(sharedWords("library_tab_songs")).performClick()
        waitFor("Songs' look") { madeAt() == clock }
    }

    @Test
    fun aSwipeToLibrarysNextTabTakenPastHalfwayAndBackLeavesTheCardsList() {
        cardInItsShell()
        playThrough(20)
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.85f, height * 0.7f))
            repeat(14) { moveBy(Offset(-width * 0.05f, 0f)) }
        }
        settle()
        compose.onNodeWithText(sharedWords("library_tab_songs")).assertIsNotSelected()
        compose.onRoot().performTouchInput {
            repeat(14) { moveBy(Offset(width * 0.05f, 0f)) }
            up()
        }
        settle()
        compose.onNodeWithText(sharedWords("library_tab_songs")).assertIsSelected()
        assertEquals("never off the screen", now - 7_200_000, madeAt())
    }

    /** A finger that ends on half a pixel can leave the pages at rest a pixel before the next tab, all of Songs off the screen. */
    @Test
    fun songsAPixelFromTheScreenIsBehindTheNextTabAndComingBackIsAFirstLook() {
        cardInItsShell()
        val pages = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.PageRight) and SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
        val songs = compose.onNodeWithText(sharedWords("library_tab_songs"))
        val rests = (0 until 60).any { n ->
            songs.performClick()
            compose.waitForIdle()
            pages.performTouchInput {
                down(Offset(1_000f, height * 0.7f))
                repeat(12) { moveBy(Offset(-40f - (n + it) % 13, 0f)) }
                moveBy(Offset(-40.5f, 0f))
                up()
            }
            compose.waitForIdle()
            pages.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value().let { it > 0.99f && it < 1f }
        }
        assertTrue("at rest a pixel before the next tab", rests)
        playThrough(20)
        assertEquals("behind it", now - 7_200_000, madeAt())
        songs.performClick()
        settle()
        assertEquals("Songs' look", clock, madeAt())
    }

    /** Whether the phone is turned over the card, or over another page with the card under it: only a list on screen stays. */
    @Test
    fun aTurnedPhoneKeepsTheListOnScreenAndTheNextLookHasANewOne() {
        cardInItsShell()
        playThrough(20)
        turn()
        waitFor("the card again") { compose.onAllNodes(tile).fetchSemanticsNodes().size == 1 }
        settle()
        assertEquals("turned", now - 7_200_000, madeAt())
        goTo = Page.Album("made-up")
        waitFor("an album over it") { compose.onAllNodes(tile).fetchSemanticsNodes().isEmpty() }
        settle()
        back()
        waitFor("the next look") { madeAt() == clock }
        settle()

        val before = madeAt()
        goTo = Page.Album("made-up")
        waitFor("an album over it again") { compose.onAllNodes(tile).fetchSemanticsNodes().isEmpty() }
        playThrough(20)
        turn()
        settle()
        assertEquals("under the album", before, madeAt())
        back()
        waitFor("back from the album") { madeAt() == clock }
        settle()

        // The app only left and opened again is no turn: the look after that one, too, is a first one.
        awayAndBack()
        settle()
        playThrough(20)
        goTo = Page.Album("made-up")
        waitFor("an album over it once more") { compose.onAllNodes(tile).fetchSemanticsNodes().isEmpty() }
        settle()
        back()
        waitFor("back from it, the app left before") { madeAt() == clock }
    }

    /** A real turn of the phone: the activity is made again and draws the shell from what the old one saved. */
    private fun turn() {
        compose.activityRule.scenario.recreate()
        compose.runOnUiThread { compose.activity.setContent(content = shell) }
        waitFor("the app drawn again") { true }
    }

    /** Back from the page with its new list, the card still has its own on it until its look ends: Play then plays that one. */
    @Test
    fun playRightAfterBackPlaysTheListTheCardStillShows() {
        cardInItsShell()
        val shown = listed()
        assertPlaysWhatItShows(shown, open = ::openItsPage) {
            waitFor("the card again") { compose.onAllNodes(tile).fetchSemanticsNodes().size == 1 }
            playTheCard()
        }
    }

    @Test
    fun playRightAfterBackPlaysTheListInsightsRowStillShows() {
        val nav = rowInItsLayers()
        val shown = listed()
        assertPlaysWhatItShows(shown, open = {
            compose.runOnUiThread { nav.open(Page.ForYou) }
            waitFor("the page's new list") { madeAt() == now }
            settle()
        }) { playInsightsRow() }
    }

    private fun assertPlaysWhatItShows(shown: List<String>, open: () -> Unit, play: () -> Unit) {
        hear(20, from = now - 3_600_000)
        open()
        assertEquals("the page's own", now, madeAt())
        val looked = CountDownLatch(1)
        val asked = reads.get()
        onRead = { looked.await(20, TimeUnit.SECONDS) }
        try {
            back()
            waitFor("the look after Back begun") { reads.get() > asked }
            play()
            assertEquals("the look still held", 1L, looked.count)
        } finally {
            onRead = {}
            looked.countDown()
        }
        settle()
        assertEquals("for-you ${now - 7_200_000}" to shown, queue())
    }

    private var goTo by mutableStateOf<Page?>(null)
    private var tabTo by mutableStateOf<DockTab?>(null)
    private var viewTo by mutableStateOf<FullScreen?>(null)

    private var insightsOnBar = false

    /** What a Play pressed asks the player for, instead of playing it ([listsShown]); null while it plays. */
    private var asked: MutableList<Pair<String, List<String>>>? = null

    /** One and the same for each activity: what an old one saved is found again by it. */
    private val shell: @Composable () -> Unit = { AppsShell() }

    @Composable
    private fun AppsShell() {
        val scope = rememberCoroutineScope()
        val toasts = remember { ToastState() }
        val app = rememberAndroidUiGraph(toasts)
        val graph = remember(app) {
            object : UiGraph by app {
                override val player = object : PlayerUiPort by app.player {
                    override fun play(songs: List<SongRef>, start: Int, source: QueueSource) {
                        asked?.add(source.key to songs.map { it.path }) ?: app.player.play(songs, start, source)
                    }
                }
                override val settings = object : SettingsStore by app.settings {
                    override suspend fun update(change: (Settings) -> Settings): Boolean = asked != null || app.settings.update(change)
                }
            }
        }
        val dock = DisplaySettings.DEFAULT_DOCK.map { if (it.tab == DockTab.INSIGHTS) it.copy(shown = insightsOnBar) else it }
        CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides graph) {
            AppShell(
                settings = Settings(nav = NavSettings(setupDone = true, whatsNewSeen = BuildConfig.VERSION_CODE), display = DisplaySettings(dock = dock)),
                onSettings = {},
                ledger = LedgerState(),
                counts = emptyMap(),
                checks = 0,
                ledgerRead = true,
                track = null,
                connected = false,
                ai = AiState(null, newEnough = true, models = null, enabled = false, progress = null, hold = null, pluggedIn = true, unrestricted = true, stopping = false),
                aiActions = AiActions({}, {}, {}, {}, { "" }),
                grants = Grants(Access(notifications = true, allFiles = true), unrestricted = true, {}, {}, {}),
                versionName = "4.7",
                checkActions = CheckActions({ _, _ -> error("not asked") }, { error("not asked") }, { error("not asked") }, { _, _ -> error("not asked") }),
                checkAnswers = remember(scope) { CheckAnswers(scope) },
                onRetryFailed = {},
                onRemove = { Removal.REMOVED },
                destination = goTo,
                onDestinationOpened = { goTo = null },
                view = viewTo,
                onViewOpened = { viewTo = null },
                tab = tabTo,
                onTabOpened = { tabTo = null },
            )
        }
    }

    /** Insights' row, on the bar's Insights or its page over Library ([page]), and For you's page in the shell's own page layers; the row's first look at the list of two hours ago done. */
    private fun rowInItsLayers(page: @Composable () -> Unit = { ForYouInsights() }): Navigator {
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        forYouOfTwoHoursAgo(since = 0)
        waitFor("the queues read") { PlayerGraph.core(compose.activity).ready.value }
        val nav = Navigator(NavState.start(DockTab.INSIGHTS))
        compose.setContent {
            Shell(nav) {
                val holder = rememberSaveableStateHolder()
                val pages = remember { SeekableTransitionState(pageLayerOf(nav.state)) }
                val swipe = remember { BackSwipe() }
                PagesBack(nav, pages, swipe, reduced = false)
                PageLayers(pages, swipe, rtl = false, reduced = false, reachable = setOf(DockTab.INSIGHTS)) { shown ->
                    holder.SaveableStateProvider(shown.key) {
                        if (shown.stack.lastOrNull() == Page.ForYou) SuggestionPage(Page.ForYou) else if (shown.stack.isNotEmpty()) page() else if (shown.tab == DockTab.INSIGHTS) ForYouInsights()
                    }
                }
            }
        }
        waitFor("the row") { compose.onAllNodes(hasContentDescription(playForYou)).fetchSemanticsNodes().size == 1 }
        settle()
        return nav
    }

    /** That page open over the row, with a new list for 20 songs heard. */
    private fun rowUnderItsPage(): Navigator {
        val nav = rowInItsLayers()
        hear(20, from = now - 3_600_000)
        compose.runOnUiThread { nav.open(Page.ForYou) }
        waitFor("the page's new list") { madeAt() == now && more.any { heard(it) != null } }
        settle()
        return nav
    }

    @Test
    fun insightsRowPlaysTheListForYousPageShowed() {
        rowUnderItsPage()
        comeBack(::back)
        playInsightsRow()
        assertEquals("for-you $now", PlayerGraph.core(compose.activity).book.value.current!!.source.key)
    }

    @Test
    fun insightsRowReadsNothingUnderForYousPage() {
        rowUnderItsPage()
        val asked = reads.get()
        playThrough(1)
        waitFor("the page's own read") { reads.get() > asked }
        settle()
        assertEquals("the page alone", asked + 1, reads.get())
    }

    private fun hold(song: Song) {
        val suggestions = SuggestionsGraph.suggestions(compose.activity)
        done { suggestions.notNow(song.ref) }
    }

    private fun hold(path: String) = hold((listOf(said, quiet, seed) + more).first { it.path == path })

    @Test
    fun forYousPageOpensWithANewListAndKeepsItWhileItIsOpenAlsoUnderAnotherPage() {
        cardInItsShell()
        hear(20, from = now - 3_600_000)
        openItsPage()
        assertEquals("the page opened on a new list", now, madeAt())
        playThrough(25)
        assertEquals("25 songs played", now, madeAt())
        awayAndBack()
        settle()
        assertEquals("the app away and back", now, madeAt())
        val shown = more.filter { it.path in listed() }
        waitFor("its first rows") { shown.count { heard(it) != null } > 3 }
        val (one, two) = shown.filter { heard(it) != null }
        hold(one)
        waitFor("the page looked again") { heard(one) == null }
        assertEquals("open", now, madeAt())
        goTo = Page.Album("made-up")
        waitFor("an album over it") { heard(two) == null }
        hold(two)
        back()
        waitFor("back on it") { shown.count { heard(it) != null } > 1 && heard(two) == null }
        assertEquals("under another page", now, madeAt())
        comeBack(::back)
        openItsPage()
        assertEquals("opened again", clock, madeAt())
    }

    /** Why this? of a song on For you's page has the mix's setting too, over the list it is for. */
    @Test
    fun anotherMixChosenInWhyThisLeavesTheListOnForYousPageAndTheNextLookIsANewOne() {
        forYouOfTwoHoursAgo(since = 0)
        page(Page.ForYou)
        waitFor("the page") { heard(said) != null }
        why(said, "lib_more_for")
        compose.onNodeWithText(text(R.string.adventure_discover)).performScrollTo().performClick()
        val store = Lyrify.settings(compose.activity)
        waitFor("the setting changed") { done { store.settings.first() }.suggestions.adventure == Adventure.DISCOVER }
        settle()
        assertEquals("on screen", now - 7_200_000, madeAt())
        awayAndBack()
        waitFor("the next look") { madeAt() == now }
    }

    /** For you's page on Library's stack and opened again on Playlists': the one there already keeps the list for both. */
    @Test
    fun forYouOpenedOnASecondTabKeepsTheListOfThePageOpenOnTheFirst() {
        cardInItsShell()
        openItsPage()
        playThrough(20)
        tabTo = DockTab.PLAYLISTS
        waitFor("Playlists") { dated(clock) == 0 }
        val asked = reads.get()
        goTo = Page.ForYou
        waitFor("the second page") { reads.get() > asked && dated(clock) == 1 }
        settle()
        assertEquals("open on both", now - 7_200_000, madeAt())
    }

    @Test
    fun forYouStaysWhileItPlaysOrWaitsAndGoesOnceItRanOutOrAutoplayTookOver() {
        forYouOfTwoHoursAgo()
        val core = PlayerGraph.core(compose.activity)
        waitFor("the queues read") { core.ready.value }
        val own = listOf(QueueItem(1, said.ref, sourceIndex = 0), QueueItem(2, quiet.ref, sourceIndex = 1))
        val autoplay = QueueItem(3, more[0].ref, suggested = Suggested.AUTOPLAY)
        var card by mutableStateOf(false)
        val player = PlayerGraph.connection(compose.activity)
        compose.setContent { Shell { if (card) rememberLibraryUi()?.let { BuiltForYouShelf(it) } else ForYouInsights() } }
        waitFor("a look with nothing playing") { madeAt() == now }
        /** Two hours and 20 plays on, with [items] at [index] in a queue of [key]'s: the app comes back, and the list [stays] or is a new one. */
        fun look(what: String, items: List<QueueItem>, index: Int, key: String = "for-you 5", playing: Boolean = false, stays: Boolean) {
            compose.runOnUiThread {
                core.change { QueueBook(queues = listOf(Queue("made-up queue", QueueSource(SourceKind.SUGGESTIONS, key, "Made up"), items, index = index)), currentId = "made-up queue") }
                @Suppress("UNCHECKED_CAST")
                val transport = OwnPlayerPort::class.java.getDeclaredField("transport").apply { isAccessible = true }.get(player) as MutableStateFlow<Transport>
                transport.value = Transport(connected = true, playing = playing, uid = items[index].uid)
            }
            waitFor("$what: the queue") { player.ui.value?.let { it.queue.source.key == key && it.item.uid == items[index].uid && it.playing == playing } == true }
            val before = madeAt()!!
            clock += 7_200_000
            hear(20, from = clock - 3_600_000)
            val asked = reads.get()
            awayAndBack()
            waitFor("$what: looked") { reads.get() > asked }
            if (stays) {
                settle()
                assertEquals(what, before, madeAt())
            } else {
                waitFor("$what: a new list") { madeAt() == clock }
            }
        }
        look("paused at its first", own, 0, stays = true)
        look("playing its last, in its New queue", own, 1, key = "for-you 5#q4", playing = true, stays = true)
        look("stopped at its last", own, 1, stays = false)
        look("paused at its last with Autoplay's after it", own + autoplay, 1, stays = true)
        look("in Autoplay's", own + autoplay, 2, playing = true, stays = false)
        look("another list", own, 0, key = "weekly-mix 5", playing = true, stays = false)
        compose.runOnUiThread { card = true }
        look("Library's card", own, 0, key = "weekly-mix 5", playing = true, stays = false)
        waitFor("the tile's words") { compose.onAllNodes(SemanticsMatcher("the tile") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { "New through the day" in it } == true }).fetchSemanticsNodes().size == 1 }
    }

    @Test
    fun theNextDayAQueueOfYesterdaysForYouAndItsNewQueueStillSayWhy() {
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        forYouOfTwoHoursAgo(since = 0)
        compose.setContent { Shell { shownIn?.let { source -> key(source.key) { PlayersWhy(source, said) } } ?: SuggestionPage(Page.ForYou) } }
        waitFor("the page") { heard(said)?.endsWith(newFrom) == true }
        val core = PlayerGraph.core(compose.activity)
        waitFor("the queues read") { core.ready.value }
        compose.onAllNodes(hasContentDescription(sharedWords("lib_play"))).onFirst().performClick()
        waitFor("the list plays") { core.book.value.current?.source?.kind == SourceKind.SUGGESTIONS }
        val old = core.book.value.current!!.source
        compose.runOnUiThread { PlayerGraph.connection(compose.activity).newQueue("Wren's", listOf(said.ref, quiet.ref), old) }
        val own = core.book.value.run { queue(saved.first())!! }.source

        clock += DAY
        awayAndBack()
        waitFor("the page has the next day's list") { madeAt() == clock }
        for (source in listOf(old, own)) {
            shownIn = source
            waitFor("the sheet read for ${source.key}") { (nodes(newFrom).fetchSemanticsNodes() + nodes(text(R.string.suggest_why_nothing)).fetchSemanticsNodes()).size == 1 }
            nodes(newFrom).assertCountEquals(1)
        }
    }

    @Test
    fun anOpenForYouPageKeepsItsListAndDateAtMidnightAndTheNextLookHasTheNewDays() {
        dayEndsIn(minutes = 3)
        forYouOfTwoHoursAgo(since = 0)
        page(Page.ForYou)
        waitFor("the page") { heard(said) != null && dated(now) == 1 }
        assertMidnightLeaves("the page") { assertEquals("its date", 1 to 0, dated(now - DAY) to dated(now)) }
        waitFor("its date") { dated(now) == 1 && dated(now - DAY) == 0 }
    }

    private val follows get() = text(R.string.suggest_reason_follows, seed.title)

    @Test
    fun upNextSaysWhyUnderAnAutoplaySongAndTheSameInItsSheet() {
        upNext(Suggested.AUTOPLAY)
        assertLines(follows)
        assertSheetSays(follows, "queue_song_more")
    }

    @Test
    fun aSongPickedAgainWhileUpNextIsOpenSaysItsNewReasonInItsRowAndItsSheet() {
        upNext(Suggested.AUTOPLAY)
        waitFor("the line it came with first") { heard(said)?.endsWith(", $follows") == true }
        val core = PlayerGraph.core(compose.activity)
        val queue = core.book.value.current!!
        val feed = runBlocking { SuggestionsGraph.suggestions(compose.activity).feed(queue.copy(items = queue.items.take(1)), Repeat.OFF, autoplay = true).single() }
        assertTrue("${feed.songs}", feed.songs.any { it.second.path == said.path })
        compose.runOnUiThread { core.upkeep { it.unsuggest(queue.id, Suggested.AUTOPLAY).suggest(feed.queueId, feed.songs, feed.by) } }
        val like = text(R.string.suggest_reason_queue, "Indie folk")
        waitFor("its new line") { heard(said)?.endsWith(", $like") == true }
        assertSheetSays(like, "queue_song_more")
        nodes(follows).assertCountEquals(0)
    }

    // A file that moves: the library is read first, then the queue takes the new path (PlayerCore.followLibrary).

    /** [said]'s line in the file [name]: heard to the end every time, by its plays. Kept at a path of before a move. */
    private fun saidHeardToEnd(name: String) {
        val file = File(folder.root, name)
        val before = made(said.title, said.artist!!, said.genre, folder = "Before").path
        file.writeText(file.readText().replace(Regex(""""path":"${Regex.escape(said.path)}"(.*?),"why":\{[^}]*\}"""), """"path":"$before","id":7$1,"why":{"type":"to_end"}"""))
        log.plays += (3 downTo 1).map { LoggedPlay(said.ref, now - it * DAY, said.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, said.durationMs)) }
    }

    private fun toEndLines(): Int = nodes(text(R.string.suggest_reason_heard_to_end)).fetchSemanticsNodes().size

    /** [said] as the library has it now, in another folder, and its [lines] on screen read again since; no queue knows yet. */
    private fun movedInTheLibrary(lines: Int): Song {
        val asked = reads.get()
        val moved = made(said.title, said.artist!!, said.genre, id = 7, folder = "Moved")
        source.result = SongsRead.Songs(listOf(seed, moved, quiet))
        source.stampNow = "v1:2"
        source.signals.tryEmit(Unit)
        waitFor("the library read again") { (LibraryGraph.repository(compose.activity).state.value as? LibraryState.Ready)?.library?.resolver?.find(said.ref)?.path == moved.path }
        waitFor("the lines asked for again") { reads.get() >= asked + lines }
        // One look at a time: this one comes after those.
        runBlocking { SuggestionsGraph.suggestions(compose.activity).taste() }
        settle()
        return moved
    }

    @Test
    fun aSongWhoseFileMovesWhileItWaitsInUpNextKeepsItsLineAtEachStep() {
        saidHeardToEnd("queue-reasons.json")
        upNext(Suggested.AUTOPLAY)
        assertSoon("its row", 1, ::toEndLines)
        settle()
        // The other suggested row asks too.
        val moved = movedInTheLibrary(lines = 2)
        assertEquals("its row before the queue takes the new path", 1, toEndLines())
        why(said, "queue_song_more")
        assertSoon("its row and its Why this? then", 2, ::toEndLines)

        compose.runOnUiThread { PlayerGraph.core(compose.activity).upkeep { book -> book.refresh { if (it.path == said.path) moved.ref else it } } }
        settle()
        assertEquals("both once the queue has it", 2, toEndLines())
    }

    @Test
    fun aSongOfAListOfSuggestionsWhoseFileMovesKeepsItsWhyThisInThePlayerAtEachStep() {
        saidHeardToEnd("for-you.json")
        var playing by mutableStateOf(said)
        compose.setContent { Shell { PlayersWhy(QueueSource(SourceKind.SUGGESTIONS, "for-you", "Made up"), playing) } }
        assertSoon("Why this?", 1, ::toEndLines)
        settle()
        val moved = movedInTheLibrary(lines = 1)
        assertEquals("Why this? before the queue takes the new path", 1, toEndLines())

        playing = moved
        settle()
        assertEquals("Why this? once the queue has it", 1, toEndLines())
    }

    @Test
    fun upNextNamesTheSongThatLedAndHasNoLineOnceThatSongHasLeftThePhone() {
        val led = """{"type":"queue","name":"Kestrel","song":"${seed.path}"}"""
        File(folder.root, "queue-reasons.json").writeText(
            """{"queues":[{"id":"made-up queue","songs":[{"path":"${said.path}","why":$led},{"path":"${quiet.path}","why":{"type":"queue","name":"Halden","song":"Music/Gone.mp3"}}]}]}""",
        )
        upNext(Suggested.AUTOPLAY)
        assertLines("More Kestrel, like Harbour Glass")
        assertSheetSaysNothingStoodOut("queue_song_more")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun upNextOnANarrowPhone() {
        upNext(Suggested.SMART_SHUFFLE)
        assertLines(follows)
        assertSheetSaysNothingStoodOut("queue_song_more")
    }

    @Test
    fun upNextSaysTheMoodsOwnReasonUnderAMoodsSong() {
        val keeper = MoodGraph.keeper(compose.activity)
        @Suppress("UNCHECKED_CAST")
        val shown = MoodKeeper::class.java.getDeclaredField("shown").apply { isAccessible = true }.get(keeper) as MutableStateFlow<MoodNow?>
        putBack += { shown.value = null }
        shown.value = MoodNow("made-up queue", mapOf(said.path to MoodReason(ReasonKind.STARTED, seed.path), quiet.path to MoodReason(ReasonKind.NONE, null)), chips = false)
        upNext(Suggested.MOOD)
        val started = text(R.string.suggest_mood_started, seed.title)
        assertLines(started)
        assertSheetSays(started, "queue_song_more")
    }

    @Composable
    private fun Shell(nav: Navigator = remember { Navigator(NavState.start(DockTab.LIBRARY)) }, content: @Composable () -> Unit) {
        val toasts = remember { ToastState() }
        val ledger = remember { mutableStateOf(LedgerState()) }
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics(), LocalLedger provides ledger, LocalToasts provides toasts, content = content)
    }

    private fun lyrics() = LyricsUi(
        ledger = LedgerState(),
        timing = PlainTiming.NO_AI,
        removal = RemovalState(leftOnDisk = { emptySet() }, remove = {}),
        connected = true,
        retrying = false,
        onRetryFailed = {},
        notWatching = false,
        onOpenNotificationAccess = {},
    )

    private companion object {
        const val DAY = 86_400_000L
        const val NOT_SINCE = ", Not played since "

        /** The steps of one seed ([assertEachListStaysThroughTheStepsOf]). */
        const val WALK = 30
    }
}
