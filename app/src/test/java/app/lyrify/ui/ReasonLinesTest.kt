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
import java.util.concurrent.atomic.AtomicInteger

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
            override suspend fun similar(artists: Collection<String>) = mapOf("Mira Solen" to listOf(SimilarArtist("Halden", 0.5f))).filterKeys { it in artists }

            override suspend fun genres(artists: Collection<String>): Map<String, List<String>> = emptyMap()
        }
        val app = compose.activity.application
        val made = Suggestions(
            log, { reads.incrementAndGet(); (LibraryGraph.repository(app).state.value as? LibraryState.Ready)?.library }, { mapOf(quiet.ref to 0L) }, Lyrify.settings(compose.activity),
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

    /** [song] heard whole from now on, through the app's play counter. */
    private fun playThrough(song: Song) {
        val counter = StatsGraph.counter(compose.activity)
        counter.onEvent(PlayEvent.Started(1, song.ref, clock, song.durationMs, PlayStart(StartedBy.PICKED, SourceKind.SUGGESTIONS, false, null)))
        counter.onEvent(PlayEvent.Position(1, song.ref, clock, 0, playing = true))
        clock += song.durationMs
        counter.onEvent(PlayEvent.Ended(1, song.ref, clock, song.durationMs, PlayEnd.FINISHED))
    }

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
    fun aSongPlayedThroughWhileForYouIsOpenLosesItsUntrueLineInItsRowAndItsSheet() {
        val file = File(folder.root, "for-you.json")
        file.writeText(file.readText().replace(""""${quiet.path}","bucket":"DISCOVER"""", """"${quiet.path}","bucket":"REDISCOVER","why":${Reason.NotSince(now - 20 * DAY).kept()}"""))
        val kept = file.readText()
        page(Page.ForYou)
        waitFor("the lines") { heard(quiet)?.contains(", Not played since ") == true && heard(said) != null }
        val (quietBefore, saidBefore, order) = Triple(heard(quiet)!!, heard(said), rows())

        playThrough(quiet)

        assertSoon("its row", quietBefore.substringBefore(", Not played since ")) { heard(quiet) }
        assertEquals("the other row", saidBefore, heard(said))
        assertEquals(order, rows())
        assertEquals("the list", kept, file.readText())
        assertSheetSaysNothingStoodOut()
    }

    @Test
    fun forYouOpenPastMidnightKeepsItsSongsAsOnePlaysAndOnlyItsLineChanges() {
        val file = File(folder.root, "for-you.json")
        val kept = file.readText()
        var open by mutableStateOf(true)
        compose.setContent { Shell { if (open) SuggestionPage(Page.ForYou) } }
        waitFor("the line") { heard(said)?.endsWith(", $newFrom") == true && heard(quiet) != null }
        val (before, order) = heard(said)!! to rows()
        clock += DAY

        playThrough(said)

        val moreFrom = text(R.string.suggest_reason_more_from, "Kestrel")
        assertSoon("its row", before.removeSuffix(newFrom) + moreFrom) { heard(said) }
        assertEquals(order, rows())
        assertEquals("the list", kept, file.readText())
        assertSheetSays(moreFrom)

        open = false
        compose.waitForIdle()
        open = true
        waitFor("the new day's list, once opened again") { file.readText().startsWith("""{"day":"${Instant.ofEpochMilli(clock).atZone(ZoneId.systemDefault()).toLocalDate()}"""") }
    }

    @Test
    fun forYouIsNotReadWhileTheAppIsStoppedAndOnceWhenItIsBackWithTheSameSongs() {
        val file = File(folder.root, "for-you.json")
        val kept = file.readText()
        page(Page.ForYou)
        waitFor("the line") { heard(said)?.endsWith(", $newFrom") == true && heard(quiet) != null }
        settle()
        val (before, order, asked) = Triple(heard(said)!!, rows(), reads.get())
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        clock += DAY

        playThrough(said)
        settle()

        assertEquals("the play logged", PlayEnd.FINISHED, log.plays.last { it.song.path == said.path }.end?.how)
        assertEquals("reads while stopped", asked, reads.get())

        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertSoon("its row", before.removeSuffix(newFrom) + text(R.string.suggest_reason_more_from, "Kestrel")) { heard(said) }
        settle()
        assertEquals("reads once back", asked + 1, reads.get())
        assertEquals(order, rows())
        assertEquals("the list", kept, file.readText())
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
        compose.runOnUiThread { core.change { QueueBook(queues = listOf(Queue(id, QueueSource(SourceKind.SONGS, "made-up", "Made up"), items)), currentId = id) } }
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

    /** Its row and Why this? know the song's play by its new path. The library is read first, then the queue takes that path (PlayerCore.followLibrary). */
    @Test
    fun aSongWhoseFileMovesWhileItWaitsInUpNextKeepsItsLine() {
        val file = File(folder.root, "queue-reasons.json")
        file.writeText(file.readText().replace(""""path":"${said.path}"""", """"path":"${said.path}","id":7""").replace("""{"type":"follows","song":"${seed.path}"}""", """{"type":"new_from","artist":"Kestrel"}"""))
        log.plays += LoggedPlay(said.ref, now - DAY, said.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, said.durationMs))
        val moreFrom = text(R.string.suggest_reason_more_from, "Kestrel")
        upNext(Suggested.AUTOPLAY)
        waitFor("the line") { heard(said)?.endsWith(", $moreFrom") == true }
        settle()
        val asked = reads.get()
        val moved = made(said.title, said.artist!!, said.genre, id = 7, folder = "Moved")
        source.result = SongsRead.Songs(listOf(seed, moved, quiet))
        source.stampNow = "v1:2"
        source.signals.tryEmit(Unit)
        waitFor("the library read again") { (LibraryGraph.repository(compose.activity).state.value as? LibraryState.Ready)?.library?.resolver?.find(said.ref)?.path == moved.path }
        waitFor("the rows read again") { reads.get() > asked }
        settle()
        compose.runOnUiThread { PlayerGraph.core(compose.activity).upkeep { book -> book.refresh { if (it.path == said.path) moved.ref else it } } }

        assertSoon("its row", moreFrom) { heard(said)?.substringAfterLast("seconds, Suggested, ") }
        why(said, "queue_song_more")
        assertSoon("its row and its Why this?", 2) { nodes(moreFrom).fetchSemanticsNodes().size }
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
    }
}
