package app.lyrify.ui

import android.app.Application
import android.os.Looper
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.backup.AppBackupStores
import app.lyrify.backup.BackupBundle
import app.lyrify.backup.BackupFixtures
import app.lyrify.backup.RestorePlan
import app.lyrify.backup.Section
import app.lyrify.backup.snapshot
import app.lyrify.data.LedgerState
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.HeldSong
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.stats.FromPlaysLooks
import app.lyrify.stats.ListeningPeriod
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayStart
import app.lyrify.stats.PlayStats
import app.lyrify.stats.StartedBy
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.facts
import app.lyrify.suggestions.SuggestionsGraph
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * From your plays on Insights' own page, over the app's own play log, stats, settings and what it keeps of its looks: its
 * place and words, how it goes, Don't show again, and that the page never waits for it. Made-up names only.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class FromPlaysCardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val putBack = ArrayList<() -> Unit>()
    private val toasts = ToastState()

    /** Not by the activity, which only the test's thread may ask for. */
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private val harbour = song("Music/KJB test/Harbour Glass.mp3", title = "Harbour Glass", artist = "Mira Solen", id = 1)
    private val copper = song("Music/KJB test/Copper Sky.mp3", title = "Copper Sky", artist = "Kestrel", id = 2)
    private val lantern = song("Music/KJB test/Slow Lantern.mp3", title = "Slow Lantern", artist = "Odile Marsh", id = 3)
    private val moss = song("Music/KJB test/Paper Moss.mp3", title = "Paper Moss", artist = "Halden", id = 4)
    private val others = (0..9).map { song("Music/KJB test/Other $it.mp3", title = "Other $it", artist = "Other $it", id = 10L + it) }
    private val now = System.currentTimeMillis()
    private val source = FakeLibrarySource(SongsRead.Songs(listOf(harbour, copper, lantern, moss) + others))

    private val title get() = text(R.string.insights_from_plays)
    private val end get() = text(R.string.insights_from_plays_end)
    private val playForYou get() = text(R.string.insights_play_song, text(R.string.suggest_for_you))

    private fun text(id: Int, vararg args: Any) = compose.activity.getString(id, *args)

    /** [song] picked and heard to its end [daysAgo], at [hour]. */
    private fun play(song: Song, daysAgo: Int, hour: Int = 9, minute: Int = 0) = ZoneId.systemDefault().let { zone ->
        LoggedPlay(
            song.ref, LocalDate.now(zone).minusDays(daysAgo.toLong()).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli(), song.durationMs, true,
            PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), null, PlayEnded(PlayEnd.FINISHED, song.durationMs),
        )
    }

    // Made once the test's own zone is set.

    /** One of the others on each of the last 12 days. */
    private val listening by lazy { (1..12).map { play(others[it % 10], it, 20) } }

    /** 9 plays, the last 100 days ago. */
    private val once by lazy { (0..8).map { play(harbour, 100 + it * 3) } }

    /** Slow Lantern right after Copper Sky on 6 days. */
    private val pairs by lazy { (1..6).flatMap { listOf(play(copper, it, 18), play(lantern, it, 18, 4)) } }

    private val fields = listOf("db", "store", "counter", "stats", "interactions", "share", "bookLog", "bookCounter").map { StatsGraph to it } + (SuggestionsGraph to "suggestions") + (PlayerGraph to "connection")

    /** The app's own objects made anew over the phone's empty storage, with a library of made-up songs. */
    @Before
    fun theAppOverMadeUpSongs() {
        // Four in the morning, whenever this runs, so no day or week turns in a test.
        val zone = TimeZone.getDefault()
        putBack += { TimeZone.setDefault(zone) }
        dayEndsIn(minutes = 20 * 60)
        @Suppress("UNCHECKED_CAST")
        val period = Class.forName("app.lyrify.ui.ListeningScreenKt").getDeclaredField("shownPeriod\$delegate").apply { isAccessible = true }.get(null) as MutableState<ListeningPeriod>
        val first = period.value
        putBack += { period.value = first }
        fields.forEach { (owner, name) -> inPlace(owner, name, null) }
        val before = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        putBack += { LibraryGraph.putRepository(before) }
        waitFor("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
        log(listening)
    }

    @After
    fun putBackTheApp() {
        gate.complete(Unit)
        settingsRead.complete(Unit)
        try {
            done { Lyrify.settings(app).update { it.copy(suggestions = Settings().suggestions) } }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            putBack.asReversed().forEach { it() }
            scope.cancel()
        }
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

    /** [work] off the main thread, whose looper runs on meanwhile. */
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

    private fun waitFor(what: String, met: () -> Boolean) = compose.waitUntil(what, 30_000) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
        met()
    }

    private fun settle() = repeat(50) {
        Thread.sleep(20)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun <T> assertSoon(what: String, expected: T, now: () -> T) {
        val end = System.nanoTime() + 15_000_000_000
        while (now() != expected && System.nanoTime() < end) {
            Thread.sleep(20)
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
        }
        assertEquals(what, expected, now())
    }

    private fun log(plays: List<LoggedPlay>) = check(done { StatsGraph.log(app).putAll(plays) })

    /** The songs on the phone are [songs] from now on. */
    private fun onThePhone(songs: List<Song>) {
        source.result = SongsRead.Songs(songs)
        source.stampNow = "v1:${songs.hashCode()}"
        source.signals.tryEmit(Unit)
        waitFor("the library read again") { (LibraryGraph.repository(app).state.value as? LibraryState.Ready)?.library?.songs?.toSet() == songs.toSet() }
    }

    private fun count(words: String) = compose.onAllNodes(hasText(words)).fetchSemanticsNodes().size

    /** What TalkBack hears of the card's rows, from the top: those with a list's words. */
    private fun rows(): List<String> = compose.onAllNodes(SemanticsMatcher("a row with its words") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.contains("You played this") == true })
        .fetchSemanticsNodes().sortedBy { it.boundsInRoot.top }.map { node -> node.config[SemanticsProperties.ContentDescription].first().let { it.substringBefore(",") + ": " + it.substring(it.indexOf("You played this")) } }

    private val month get() = DateUtils.formatDateTime(app, once.first().startedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY)
    private val nine get() = "Harbour Glass: You played this 9 times, last in $month"
    private val after = "Slow Lantern: You played this after Copper Sky on 6 days"

    /** The page's list, not the stories row in it, which scrolls sideways. */
    private fun cards() = compose.onNode(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

    private val played = ArrayList<Triple<List<SongRef>, Int, QueueSource>>()
    private var saves = true

    /** Until it is complete the page's settings are not read. */
    private var settingsRead = CompletableDeferred(Unit)
    private lateinit var input: InputModeManager

    /** How often the rows were counted, each time once [gate] is complete, by [statsThatWait]. */
    private val asked = AtomicInteger()

    @Volatile
    private var gate = CompletableDeferred(Unit)

    private fun statsThatWait() {
        val library = { (LibraryGraph.repository(app).state.value as? LibraryState.Ready)?.library }
        val looks = FromPlaysLooks(null, { plays, its, zone, now, of -> asked.incrementAndGet(); gate.await(); facts(plays, its, zone, now, of) }, never = { Lyrify.settings(app).settings.first().suggestions.never.map { it.song } })
        inPlace(StatsGraph, "stats", PlayStats(StatsGraph.log(app), library, fromPlays = looks))
    }

    /** The rows asked for as the page asks, after any ask of its own. */
    private fun ask() = done { StatsGraph.stats(app).fromPlays(System.currentTimeMillis(), ZoneId.systemDefault()) }

    private fun never(vararg songs: Song) = done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(never = songs.map { song -> HeldSong(song.ref, now) })) } }

    @Composable
    private fun Shell(direction: LayoutDirection, content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.INSIGHTS)) }
        val ledger = remember { mutableStateOf(LedgerState()) }
        val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
        val own = rememberAndroidUiGraph(toasts)
        val graph = remember(own) {
            object : UiGraph by own {
                override val player = object : PlayerUiPort by own.player {
                    override fun play(songs: List<SongRef>, start: Int, source: QueueSource) {
                        played += Triple(songs, start, source)
                    }
                }
                override val settings = object : SettingsStore by own.settings {
                    override val settings = own.settings.settings.onStart { settingsRead.await() }

                    override suspend fun update(change: (Settings) -> Settings): Boolean = saves && own.settings.update(change)
                }
            }
        }
        CompositionLocalProvider(LocalUiGraph provides graph, LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides ledger, LocalToasts provides toasts, LocalLayoutDirection provides direction) {
            input = LocalInputModeManager.current
            content()
        }
    }

    /** Insights' page of all time, at For you. */
    private fun insights(direction: LayoutDirection = LayoutDirection.Ltr) {
        compose.runOnUiThread { compose.activity.setContent { Shell(direction) { ListeningPage(Page.Listening, DockTab.INSIGHTS, root = true) } } }
        waitFor("the cards") { compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() && count(text(R.string.stats_all_time)) > 0 }
        compose.onNodeWithText(text(R.string.stats_all_time)).performClick()
        settle()
        assertSoon("the page's own cards", true) { runCatching { cards().performScrollToKey("FOR_YOU") }.isSuccess }
        waitFor("For you") { compose.onAllNodes(hasContentDescription(playForYou)).fetchSemanticsNodes().isNotEmpty() }
        settle()
    }

    private fun toTheCard() {
        assertSoon("the card", true) { runCatching { cards().performScrollToNode(hasText(end)) }.isSuccess }
        settle()
    }

    /** Insights left and opened again. */
    private fun leaveAndComeBack() {
        compose.runOnUiThread { compose.activity.setContent { } }
        settle()
        insights()
    }

    /** Insights as after a start of KJB. */
    private fun startAgain() {
        inPlace(StatsGraph, "stats", null)
        leaveAndComeBack()
    }

    @Test
    fun theCardStandsRightAfterForYouWithTheListsWordsAndSongInfosNumber() {
        log(once + pairs)
        insights()
        toTheCard()
        assertEquals("From your plays" to "Don't show again", title to end)
        assertEquals(listOf(nine, after), rows())
        val info = done { StatsGraph.plays(app).plays(harbour.ref) }!!
        assertEquals("as Song info", 9 to once.first().startedAt, info.count to info.lastPlayedAt)
        cards().performScrollToKey("FOR_YOU")
        settle()
        val top = { words: String -> compose.onNodeWithText(words).fetchSemanticsNode().boundsInRoot.top }
        val forYou = compose.onNodeWithContentDescription(playForYou).fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("under For you", top(title) >= forYou)
        assertEquals("learned nothing", 0, compose.onAllNodes(hasText("learned", substring = true, ignoreCase = true)).fetchSemanticsNodes().size)
    }

    @Test
    fun withNothingTrueToSayThereIsNoCardAndNoWordOfIt() {
        log(once.drop(4) + pairs.drop(2))
        insights()
        assertSoon("the look done", true) { File(app.filesDir, "from-plays.json").exists() }
        settle()
        cards().performScrollToKey("DAYS")
        cards().performScrollToKey("FOR_YOU")
        settle()
        assertEquals("title, button and rows", Triple(0, 0, emptyList<String>()), Triple(count(title), count(end), rows()))
        assertTrue("no room for it either", runCatching { cards().performScrollToKey("FROM_PLAYS") }.isFailure)
    }

    @Test
    fun aRowGoesOnceItsSongIsHeardOrGoneAndTakesItsNewNameAndTheCardGoesWithTheLast() {
        log(once + pairs + (0..7).map { play(moss, 101 + it * 3) })
        insights()
        toTheCard()
        assertEquals(listOf(nine, after), rows())
        onThePhone(listOf(harbour.copy(title = "Harbour Glass at Night"), copper, lantern, moss) + others)
        assertSoon("renamed", listOf(nine.replace("Glass", "Glass at Night"), after)) { rows() }

        val counter = StatsGraph.counter(app)
        val now = System.currentTimeMillis()
        counter.onEvent(PlayEvent.Started(1, harbour.ref, now - 200_000, harbour.durationMs, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null)))
        counter.onEvent(PlayEvent.Position(1, harbour.ref, now - 200_000, 0, playing = true))
        counter.onEvent(PlayEvent.Ended(1, harbour.ref, now, harbour.durationMs, PlayEnd.FINISHED))
        assertSoon("the play counted", 10) { done { StatsGraph.plays(app).plays(harbour.ref) }?.count }
        // The page reads the plays again 3 seconds after it last did, by Compose's clock, which stands but for the test.
        assertSoon("heard again", listOf(after)) {
            compose.mainClock.advanceTimeBy(3_000)
            rows()
        }

        onThePhone(listOf(harbour, copper, moss) + others)
        assertSoon("the other gone", 0 to 0) { count(title) to count(end) }
    }

    @Test
    fun theCardIsTheSameAfterAStartThoughMoreIsTrueByThen() {
        log(once)
        insights()
        toTheCard()
        assertEquals(listOf(nine), rows())
        log(pairs)
        startAgain()
        toTheCard()
        assertEquals("after a start", listOf(nine), rows())
    }

    @Test
    fun dontShowAgainEndsItAtOnceAndUndoBringsTheSameBack() {
        log(once + pairs)
        insights()
        toTheCard()
        compose.onNodeWithText(end).performClick()
        waitFor("the message") { toasts.current != null }
        assertEquals("From your plays won't show again" to text(R.string.player_undo), toasts.current?.toast?.let { it.text to it.action })
        assertSoon("the card, once ended", 0 to emptyList<String>()) { count(title) to rows() }
        settle()
        assertEquals("while the message stands", 0, count(title))
        compose.runOnUiThread { toasts.current?.dismiss(acted = true) }
        assertSoon("Undo", 1 to listOf(nine, after)) { count(title) to rows() }
        assertEquals(true, done { Lyrify.settings(app).settings.first() }.suggestions.fromPlaysCard)
    }

    @Test
    fun anUndoThatCannotBeSavedIsOfferedAgain() {
        log(once)
        insights()
        toTheCard()
        compose.onNodeWithText(end).performClick()
        waitFor("the message") { toasts.current != null }
        saves = false
        compose.runOnUiThread { toasts.current?.dismiss(acted = true) }
        assertSoon("Undo not saved", text(R.string.suggest_not_saved) to text(R.string.player_undo)) { toasts.current?.toast?.let { it.text to it.action } }
        assertEquals("the card meanwhile", 0, count(title))
        saves = true
        compose.runOnUiThread { toasts.current?.dismiss(acted = true) }
        assertSoon("Undo saved", 1 to listOf(nine)) { count(title) to rows() }
    }

    @Test
    fun comingBackTheCardIsThereWhileItsRowsAreCountedAgain() {
        log(once + pairs)
        statsThatWait()
        insights()
        toTheCard()
        gate = CompletableDeferred()
        // Heard again meanwhile, so the new count says something else than the rows kept.
        log(listOf(play(harbour, 1, 12)))
        leaveAndComeBack()
        assertSoon("while they are counted", listOf(nine, after)) {
            runCatching { cards().performScrollToNode(hasText(end)) }
            rows()
        }
        assertSoon("the count begun again", true) { asked.get() > 1 }
        gate.complete(Unit)
        assertSoon("once counted", listOf(after)) { rows() }
    }

    @Test
    fun noCardIsDrawnBeforeTheSettingsAreReadSoThisOneMovesNone() {
        log(once + pairs)
        insights()
        compose.runOnUiThread { compose.activity.setContent { } }
        settle()
        settingsRead = CompletableDeferred()
        compose.runOnUiThread { compose.activity.setContent { Shell(LayoutDirection.Ltr) { ListeningPage(Page.Listening, DockTab.INSIGHTS, root = true) } } }
        waitFor("the page's menu") { compose.onAllNodes(hasContentDescription(text(R.string.menu_more))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(text(R.string.menu_more)).performClick()
        assertSoon("the page read", 1) { count(text(R.string.insights_share)) }
        assertTrue("a card before the settings", runCatching { cards().performScrollToKey("TIME") }.isFailure)
        settingsRead.complete(Unit)
        toTheCard()
        assertEquals(listOf(nine, after), rows())
    }

    @Test
    fun songsMarkedNeverSuggestLeaveTheOpenCard() {
        log(once + pairs)
        insights()
        toTheCard()
        never(harbour)
        assertSoon("one marked", listOf(after)) { rows() }
        never(harbour, copper)
        assertSoon("and the one the other is picked after", 0 to emptyList<String>()) { count(title) to rows() }
    }

    @Test
    fun aRowKeepsTheFocusAsTheOneAboveItGoes() {
        log(once + pairs)
        insights()
        toTheCard()
        assertTrue("on a keyboard", compose.runOnIdle { input.requestInputMode(InputMode.Keyboard) })
        val row = compose.onNode(hasContentDescription("Slow Lantern,", substring = true))
        row.performSemanticsAction(SemanticsActions.RequestFocus)
        assertSoon("the focus", true) { row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) }
        never(harbour)
        assertSoon("the one above gone", listOf(after)) { rows() }
        assertEquals("the focus still", true, row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused))
    }

    /**
     * A new year for the play and the phone at once: a play as many days ago as a 31 December, to the minute, and the zone 10
     * minutes further on than the day has left. Those are 5 real hours, so the day turns early on no machine, however slow.
     */
    @Test
    fun theMonthFollowsTheDayWithThePageOpen() {
        dayEndsIn(minutes = 300)
        val today = LocalDate.now(ZoneId.systemDefault())
        val eve = (1L..2L).map { LocalDate.of(today.year, 12, 31).minusYears(it) }.first { ChronoUnit.DAYS.between(it, today) > 80 }
        val last = now - ChronoUnit.DAYS.between(eve, today) * 86_400_000L
        log((0..8).map { play(harbour, 1).copy(startedAt = last - it * 3 * 86_400_000L) })
        // Looked for as of tomorrow, so the turn of a Sunday starts no new week.
        done { StatsGraph.stats(app).fromPlays(now + 86_400_000L, ZoneId.systemDefault()) }
        insights()
        toTheCard()
        val words = { "Harbour Glass: You played this 9 times, last in " + DateUtils.formatDateTime(app, last, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY) }
        val before = words()
        assertEquals(listOf(before), rows())
        dayEndsIn(minutes = 300, later = 310)
        assertNotEquals("the month", before, words())
        compose.mainClock.advanceTimeBy(301 * 60_000)
        assertSoon("the day turned", listOf(words())) { rows() }
    }

    @Test
    fun endedItStaysAwayAfterAStartAndInABackup() {
        log(once + pairs)
        insights()
        toTheCard()
        compose.onNodeWithText(end).performClick()
        assertSoon("the card, once ended", 0) { count(title) }
        compose.runOnUiThread { toasts.current?.dismiss() }
        startAgain()
        assertEquals("true still", 2, ask().size)
        settle()
        assertEquals("after a start", 0, count(title))
        leaveAndComeBack()
        assertEquals("with rows kept", 0, count(title))

        val backup = done { ByteArrayOutputStream().also { BackupBundle.write(AppBackupStores(app).snapshot(), source.songs(), "4.7.1", 1, it) }.toByteArray() }
        // As a phone that shows it.
        done { Lyrify.settings(app).update { it.copy(suggestions = Settings().suggestions) } }
        startAgain()
        toTheCard()
        assertEquals("shown before the restore", listOf(nine, after), rows())
        done { RestorePlan(BackupFixtures.contents(backup), source.songs()).apply(setOf(Section.SETTINGS), AppBackupStores(app), { "new" }) }
        assertSoon("after the restore", 0) { count(title) }
    }

    @Test
    fun whenItCannotBeSavedTheCardStaysAndTheMessageSaysSo() {
        log(once)
        insights()
        toTheCard()
        saves = false
        compose.onNodeWithText(end).performClick()
        waitFor("the message") { toasts.current != null }
        assertEquals(text(R.string.suggest_not_saved) to null, toasts.current?.toast?.let { it.text to it.action })
        settle()
        assertEquals(listOf(nine), rows())
    }

    @Test
    fun insightsShowsItsCardsWhileTheRowsAreCountedAndCountsNothingOnceEnded() {
        log(once + pairs)
        gate = CompletableDeferred()
        statsThatWait()
        insights()
        assertSoon("the count begun", 1) { asked.get() }
        cards().performScrollToKey("DAYS")
        cards().performScrollToKey("SONGS")
        cards().performScrollToKey("FOR_YOU")
        settle()
        assertEquals("not yet", 0, count(title))
        gate.complete(Unit)
        toTheCard()
        assertSoon("once counted", listOf(nine, after)) { rows() }

        done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(fromPlaysCard = false)) } }
        assertSoon("ended", 0) { count(title) }
        val before = asked.get()
        leaveAndComeBack()
        ask()
        assertEquals("counts once ended, with the test's own", before + 1, asked.get())
        done { Lyrify.settings(app).update { it.copy(suggestions = Settings().suggestions) } }
        assertSoon("counted for the page again", true) { asked.get() > before + 1 }
    }

    @Test
    fun aRowPlaysItsSongAndItsDotsOpenItsSheet() {
        log(once + pairs)
        insights()
        toTheCard()
        compose.onNode(hasContentDescription("Slow Lantern,", substring = true)).performClick()
        settle()
        assertEquals(listOf(Triple(listOf(harbour.ref, lantern.ref), 1, QueueSource(SourceKind.PICKED, "insights-from-plays", title))), played)
        val titles = { listOf("Harbour Glass", "Slow Lantern").map { compose.onAllNodes(hasText(it), useUnmergedTree = true).fetchSemanticsNodes().size } }
        val (harbours, lanterns) = titles()
        compose.onNodeWithContentDescription(sharedWords("lib_more_for", "Harbour Glass")).performClick()
        assertSoon("the song's sheet", true) { compose.onAllNodes(hasText(sharedWords("lib_song_info"))).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("the sheet's song", listOf(harbours + 1, lanterns), titles())
    }

    /** The card's words and button whole and on the screen. */
    private fun assertWhole(direction: LayoutDirection = LayoutDirection.Ltr) {
        log(once + pairs)
        insights(direction)
        toTheCard()
        for (words in listOf(title, nine.substringAfter(": "), after.substringAfter(": "), end)) {
            val its = compose.onNode(hasText(words), useUnmergedTree = true)
            cards().performScrollToNode(if (words == title || words == end) hasText(words) else hasContentDescription(words, substring = true))
            settle()
            val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val node = its.fetchSemanticsNode()
            val bounds = node.boundsInRoot
            assertTrue("of the card, $words: $bounds in $screen", bounds.width > 0 && bounds.height > 0)
            // Its bounds are cut where the screen or the card ends, its size is not.
            assertEquals("of the card, $words, all of its width", node.size.width.toFloat(), bounds.width, 1f)
            assertEquals("of the card, $words, all of its height", node.size.height.toFloat(), bounds.height, 1f)
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun theCardIsWholeOnANarrowPhoneWithTheLargestText() {
        RuntimeEnvironment.setFontScale(2f)
        assertWhole()
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land-xxhdpi")
    fun theCardIsWholeOnATurnedPhone() = assertWhole()

    @Test
    fun theCardIsWholeFromRightToLeft() = assertWhole(LayoutDirection.Rtl)

    private fun FakeLibrarySource.songs(): List<Song> = (result as SongsRead.Songs).songs
}
