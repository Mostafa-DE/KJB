package app.lyrify.ui

import android.content.ComponentName
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayCounter
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayLogStore
import app.lyrify.stats.PlayStart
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
import app.lyrify.suggestions.Suggestions
import app.lyrify.suggestions.SuggestionsGraph
import app.lyrify.suggestions.Weights
import app.lyrify.suggestions.kept
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.datetime.toKotlinDayOfWeek

/**
 * A suggested song's line on the app's own pages: For you, the weekly mix, More like this and Up next. The row says why
 * the song came and Why this? says the same; one with no clear reason has no line, no gap and nothing more for TalkBack,
 * and its Why this? says so. Made-up names only.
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

    /** How often a taste was built: each asks once who is similar. */
    private val tastes = AtomicInteger()

    /** Run once the log was read whole, before the suggestions have it. */
    @Volatile
    private var onceRead: () -> Unit = {}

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
        val made = Suggestions(
            plays, { reads.incrementAndGet(); (LibraryGraph.repository(app).state.value as? LibraryState.Ready)?.library }, { mapOf(quiet.ref to 0L) }, Lyrify.settings(compose.activity),
            forYouFile = File(folder.root, "for-you.json"), clock = { clock }, similar = alike, weeklyFile = File(folder.root, "weekly-mix.json"), queueReasonsFile = File(folder.root, "queue-reasons.json"),
        )
        inPlace(SuggestionsGraph, "suggestions", made)
        inPlace(StatsGraph, "counter", PlayCounter(log, MutableStateFlow(50), scope))
        source.result = SongsRead.Songs(listOf(seed, said, quiet))
        val library = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        putBack += { LibraryGraph.putRepository(library) }
        inPlace(PlayerGraph, "connection", null)
        waitFor("the library read") { LibraryGraph.repository(compose.activity).state.value is LibraryState.Ready }
    }

    @After
    fun putBackTheApp() {
        runBlocking { Lyrify.settings(compose.activity).update { it.copy(suggestions = Settings().suggestions) } }
        compose.runOnUiThread { PlayerGraph.core(compose.activity).change { QueueBook() } }
        putBack.asReversed().forEach { it() }
        scope.cancel()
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

    /** A second for whatever still runs. */
    private fun settle() = repeat(50) {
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
        runBlocking { Lyrify.settings(compose.activity).update { it.copy(suggestions = it.suggestions.copy(showReasons = on)) } }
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
    fun forYouOpenPastMidnightKeepsItsSongsAsOnePlaysAndOnlyItsLineChanges() {
        val kept = quietNotPlayedSince()
        val file = File(folder.root, "for-you.json")
        var open by mutableStateOf(true)
        compose.setContent { Shell { if (open) SuggestionPage(Page.ForYou) } }
        linesShown()
        val (before, order) = heard(quiet)!! to rows()
        clock += DAY

        play(quiet, quiet.durationMs)
        end(quiet, quiet.durationMs, PlayEnd.FINISHED)

        assertSoon("its row", before.substringBefore(NOT_SINCE)) { heard(quiet) }
        assertEquals(order, rows())
        assertEquals("the list", kept, file.readText())
        assertSheetSaysNothingStoodOut()

        open = false
        compose.waitForIdle()
        open = true
        waitFor("the new day's list, once opened again") { file.readText().startsWith("""{"day":"${Instant.ofEpochMilli(clock).atZone(ZoneId.systemDefault()).toLocalDate()}"""") }
    }

    @Test
    fun forYouIsNotReadWhileTheAppIsStoppedAndOnceWhenItIsBackWithTheSameSongs() = assertNotReadWhileStopped(Page.ForYou, "for-you.json", later = DAY)

    @Test
    fun theWeeklyMixIsNotReadWhileTheAppIsStoppedAndOnceWhenItIsBackWithTheSameSongs() = assertNotReadWhileStopped(Page.WeeklyMix, "weekly-mix.json", later = 0)

    private fun assertNotReadWhileStopped(page: Page.SuggestionPages, name: String, later: Long) {
        val kept = quietNotPlayedSince(name)
        page(page)
        linesShown()
        settle()
        val (before, order, asked) = Triple(heard(quiet)!!, rows(), reads.get())
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        clock += later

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
    fun aSongYouSkippedSaysInItsSheetThatItRestsAndNeverInItsRow() {
        val skip = now - DAY / 2
        log.plays += LoggedPlay(said.ref, skip, 3_000, false, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.NEXT, 3_000))
        page(Page.ForYou)
        assertLines(newFrom)
        assertSheetSays(newFrom)
        val rests = text(R.string.suggest_why_rests, dayWords(compose.activity, skip + Weights().skipRestMs))
        waitFor("the rest") { nodes(rests).fetchSemanticsNodes().size == 1 }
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

    @Test
    fun aSongSkippedOnAFewDaysSaysInItsSheetWhatBringsItBack() {
        log.plays += (3 downTo 1).map { LoggedPlay(said.ref, now - it * DAY, 3_000, false, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.NEXT, 3_000)) }
        page(Page.ForYou)
        waitFor("the page") { heard(said) != null }
        why(said, "lib_more_for")
        val left = SemanticsMatcher("left out") { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { "it is left out until" in it.text } == true }
        waitFor("held out") { compose.onAllNodes(left, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        nodes("You skipped it on a few days, so it is left out until you play it through.").assertCountEquals(1)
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
    private fun Shell(content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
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
    }
}
