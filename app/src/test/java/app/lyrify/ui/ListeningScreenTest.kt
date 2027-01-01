package app.lyrify.ui

import app.lyrify.library.song
import app.lyrify.settings.LibraryTab
import app.lyrify.stats.Fact
import app.lyrify.stats.FromPlays
import app.lyrify.stats.InsightsCards
import app.lyrify.stats.TopCard
import app.lyrify.stats.Totals
import app.lyrify.stats.fakeInsightsPage
import app.lyrify.ui.InsightsCardKind.ALBUMS
import app.lyrify.ui.InsightsCardKind.ARTISTS
import app.lyrify.ui.InsightsCardKind.CAMP
import app.lyrify.ui.InsightsCardKind.CLOCK
import app.lyrify.ui.InsightsCardKind.DAYS
import app.lyrify.ui.InsightsCardKind.EMPTY
import app.lyrify.ui.InsightsCardKind.FOR_YOU
import app.lyrify.ui.InsightsCardKind.FOUND
import app.lyrify.ui.InsightsCardKind.FRIENDS
import app.lyrify.ui.InsightsCardKind.FROM_PLAYS
import app.lyrify.ui.InsightsCardKind.HOW
import app.lyrify.ui.InsightsCardKind.LIBRARY
import app.lyrify.ui.InsightsCardKind.LYRICS
import app.lyrify.ui.InsightsCardKind.MILESTONES
import app.lyrify.ui.InsightsCardKind.MOMENTS
import app.lyrify.ui.InsightsCardKind.OUTPUTS
import app.lyrify.ui.InsightsCardKind.PRIVATE
import app.lyrify.ui.InsightsCardKind.SEARCHES
import app.lyrify.ui.InsightsCardKind.SONGS
import app.lyrify.ui.InsightsCardKind.SPOKEN
import app.lyrify.ui.InsightsCardKind.STORIES
import app.lyrify.ui.InsightsCardKind.TASTE
import app.lyrify.ui.InsightsCardKind.TIME
import app.lyrify.ui.InsightsCardKind.TRAITS
import app.lyrify.uiSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What Insights shows, as pure logic and, where only the wiring can say it, as its source. */
class ListeningScreenTest {
    @Test
    fun `listening time is whole minutes, rounded, then hours and minutes from an hour on`() {
        assertEquals(ListenedTime(0, 0), listenedTime(0))
        assertEquals(ListenedTime(0, 0), listenedTime(29_999))
        assertEquals(ListenedTime(0, 1), listenedTime(30_000))
        assertEquals(ListenedTime(0, 59), listenedTime(59 * MINUTE + 29_999))
        assertEquals(ListenedTime(1, 0), listenedTime(59 * MINUTE + 30_000))
        assertEquals(ListenedTime(3, 20), listenedTime((3 * 60 + 20) * MINUTE))
        assertEquals(ListenedTime(1_234, 5), listenedTime((1_234 * 60 + 5) * MINUTE))
        assertEquals(ListenedTime(0, 0), listenedTime(-5_000))
    }

    @Test
    fun `a top list shows its first 5, and View all only when there are more`() {
        assertEquals(listOf(1, 2, 3, 4, 5) to true, topPreview((1..6).toList()))
        assertEquals(listOf(1, 2, 3, 4, 5) to false, topPreview((1..5).toList()))
        assertEquals(emptyList<Int>() to false, topPreview(emptyList<Int>()))
    }

    // The redesign (IN2U): which cards show

    @Test
    fun `every card shows in the mockup's order when the page has it`() {
        assertEquals(
            // Changed on purpose (IN3): Where you listen and Top playlists after your searches, as the mockup has them.
            // Camp (KJB 4.4, ci1) follows you and your friends.
            // TEST CHANGED (4.7.2): From your plays right after For you, once it has a row.
            listOf(STORIES, TIME, FOR_YOU, FROM_PLAYS, DAYS, CLOCK, ARTISTS, SONGS, ALBUMS, TASTE, HOW, MOMENTS, FOUND, FRIENDS, CAMP, LYRICS, SEARCHES, OUTPUTS, SPOKEN, LIBRARY, TRAITS, MILESTONES, PRIVATE),
            insightsCardsOf(fakeInsightsPage().cards.copy(fromPlays = listOf(FromPlays(song("Music/Mira Solen/Harbour Glass.mp3"), Fact.Times(9, 0))))),
        )
    }

    @Test
    fun `a card without its data does not show, so there are no empty boxes`() {
        // Nothing heard: the empty state where your time goes, and the note; no stories, no For you.
        assertEquals(listOf(EMPTY, PRIVATE), insightsCardsOf(InsightsCards()))
        val full = fakeInsightsPage().cards
        // A top list with no rows, no friends to match, no Camp, nothing that read lyrics or hearted: none of their cards.
        val thin = full.copy(
            artists = TopCard(emptyList(), compared = false),
            friends = full.friends?.copy(matches = emptyList()),
            camp = null,
            lyrics = null,
            favourites = null,
            moments = emptyList(),
            traits = emptyList(),
        )
        val shown = insightsCardsOf(thin)
        listOf(ARTISTS, FRIENDS, CAMP, LYRICS, MOMENTS, TRAITS).forEach { assertFalse("$it", it in shown) }
        // New to you stands for comebacks or quiet favourites alone; read along for new favourites alone.
        assertTrue(FOUND in insightsCardsOf(full.copy(found = null, forgotten = emptyList())))
        assertTrue(LYRICS in insightsCardsOf(full.copy(lyrics = null)))
        assertFalse(FOUND in insightsCardsOf(full.copy(found = null, comebacks = emptyList(), forgotten = emptyList())))
        // The stories row stands for past recaps even in a quiet period.
        assertEquals(listOf(STORIES, EMPTY, PRIVATE), insightsCardsOf(InsightsCards(recaps = full.recaps)))
    }

    @Test
    fun `the stories row follows this month's and this year's own time, so a quiet week keeps it and no ring opens an empty story`() {
        val some = Totals(heardMs = 90 * 60_000L, plays = 30, songs = 20, artists = 8, albums = 10)
        // A quiet week in a month with time: the row stays, the month and the year so far in it.
        assertEquals(listOf(STORIES, EMPTY, PRIVATE), insightsCardsOf(InsightsCards(monthSoFar = some, yearSoFar = some)))
        assertEquals(listOf(STORIES, EMPTY, PRIVATE), insightsCardsOf(InsightsCards(yearSoFar = some)))
        // Your time alone (a week of last month's days, nothing this month or recap yet) makes no row of empty rings.
        assertFalse(STORIES in insightsCardsOf(fakeInsightsPage().cards.copy(recaps = emptyList(), monthSoFar = null, yearSoFar = null)))
        val story = source("InsightsStory.kt")
        assertTrue(story.contains("if (page.cards.monthSoFar != null) {"))
        assertEquals(2, Regex(Regex.escape("page.cards.yearSoFar != null")).findAll(story).count())
        assertFalse(story.contains("val going = page.cards.time != null"))
    }

    @Test
    fun `where you listen and top playlists stand side by side with either's data, and hide cleanly until plays keep it`() {
        val full = fakeInsightsPage().cards
        assertTrue(OUTPUTS in insightsCardsOf(full.copy(playlists = null)))
        assertTrue(OUTPUTS in insightsCardsOf(full.copy(outputs = null)))
        assertFalse(OUTPUTS in insightsCardsOf(full.copy(outputs = null, playlists = null)))
        val listening = source("ListeningScreen.kt")
        assertTrue(listening.contains("InsightsCardKind.OUTPUTS -> WhereAndPlaylists(cards.outputs, cards.playlists, onOpen)"))
        val tiles = source("InsightsYou.kt").substringAfter("internal fun WhereAndPlaylists(").substringBefore("\n// ")
        // Each a bento tile as Read along's, a playlist opening its page, the outputs' bars growing as the race's do.
        listOf("BentoTile(R.drawable.ic_headphones", "BentoTile(R.drawable.ic_queue_music", "onOpen(Page.Playlist(top.item.id))", "MosaicTile(top.item.songs, size = 34.dp, corner = 9.dp)", "GROW_DELAY_MS + k * GROW_STEP_MS")
            .forEach { assertTrue(it, tiles.contains(it)) }
        // Wired and USB are one row, named as the mockup names it, not the equalizer's "Wired headphones" (IN4).
        assertTrue(tiles.contains("Triple(R.drawable.ic_headset_mic, R.string.insights_where_headphones, outputs.headphones)"))
    }

    /** Sense audit M-10c: the ring button beside the menu plays the same story. */
    @Test
    fun `Wren's Insights bar plays the story from its ring button only, not again from the menu`() {
        val listening = source("ListeningScreen.kt")
        assertTrue(listening.contains("StoryButton(story)"))
        assertFalse(listening.contains("MenuRow(stringResource(R.string.insights_story_play_yours)"))
    }

    @Test
    fun `the page's menu opens Leave songs out of Insights, a switch for each song played, the most played first`() {
        val listening = source("ListeningScreen.kt")
        listOf(
            "MenuRow(stringResource(R.string.insights_leave_out), R.drawable.ic_visibility_off, {",
            "onOpen(Page.InsightsLeftOut)",
            "Page.InsightsLeftOut -> LeftOutPage(back)",
            "leftOutOfInsights = if (out) others + song.ref else others",
        ).forEach { assertTrue(it, listening.contains(it)) }
        // The songs played are read once the library is there and again when it changes, as Most played's rows are: read
        // while it loads, Most played has none, and the page would say nothing was played until reopened.
        val page = listening.substringAfter("private fun LeftOutPage(").substringBefore("\n}\n")
        assertTrue(page.contains("produceState<Map<String, SongPlays>?>(null, ui.library) { value = ui.library?.let { StatsGraph.stats(context).everySong() } }"))
        assertFalse(page.contains("produceState<List<SongPlays>?>(null) {"))
        // Changed on purpose (IN4, lead 2026-11-25): every song Insights counts can be left out, so the page lists every
        // song played, hidden ones, those in Folders to skip and podcast episodes too (everySong, found by the resolver,
        // which knows them all), not Most played's songs; a book's parts are the book's.
        assertFalse(page.contains("mostPlayed("))
        assertTrue(page.contains("played?.values?.mapNotNull { plays -> library.resolver.find(plays.song)?.takeIf { library.bookOf(it.path) == null }?.let { it to plays.count } }?.sortedByDescending { it.second }"))
        // The row is Hidden songs' row with a switch in place of its button, one TalkBack stop that switches it.
        val row = uiSources().single { it.name == "LibraryHiding.kt" }.readText().substringAfter("\nfun HiddenRow(").substringBefore("\n}\n")
        assertTrue(row.contains("Modifier.toggleable(switch, role = Role.Switch) { onClick() }"))
        assertTrue(row.contains("LyrifySwitch(switch)"))
    }

    @Test
    fun `the page draws the cards insightsCardsOf names, each arriving as it scrolls in`() {
        val listening = source("ListeningScreen.kt")
        val cards = listening.substringAfter("private fun LazyListScope.insightsCards(").substringBefore("\n}\n")
        assertTrue(cards.contains("insightsCardsOf(cards).forEach"))
        // Every card but the stories row, For you, the empty state and the note arrives ([Arriving]).
        assertTrue(cards.contains("Arriving(key.name, list, arrived, period.kind"))
    }

    // Reading

    @Test
    fun `Insights are worked out only while they show, the app on screen, and at most every few seconds as plays are written`() {
        val listening = source("ListeningScreen.kt")
        val reads = listening.substringAfter("internal fun <T> rememberStats(").substringBefore("\n}\n")
        listOf(
            "val shown = LocalLayerHeaded.current",
            "if (!shown) return@produceState",
            "lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED)",
            "StatsGraph.writes(context).conflate().collect",
            "delay(REREAD_MS)",
        ).forEach { assertTrue(it, reads.contains(it)) }
        assertTrue(listening.contains("private const val REREAD_MS: Long = 3_000"))
        // The page and the story read in2d's page model, never the cards' own sums.
        assertTrue(listening.contains("StatsGraph.stats(context).page(period, System.currentTimeMillis(), phoneCalendar())"))
        assertTrue(source("InsightsStory.kt").contains("stats.page(month, System.currentTimeMillis(), phoneCalendar())"))
    }

    @Test
    fun `against the period before is a whole percent of it, nothing without it`() {
        assertEquals(40, percentChange(140, 100))
        assertEquals(-25, percentChange(75, 100))
        assertEquals(0, percentChange(100, 100))
        // Rounded: a third more.
        assertEquals(33, percentChange(4, 3))
        assertEquals(0, percentChange(500, 0))
    }

    @Test
    fun `the recap card sits first on every Library tab, only in Library itself, and opens the month's recap page`() {
        val library = uiSources().single { it.name == "LibraryScreen.kt" }.readText() + uiSources().single { it.name == "LibraryTabs.kt" }.readText() + uiSources().single { it.name == "BooksScreen.kt" }.readText()
        val lines = library.lines()
        LibraryTab.entries.forEach { tab ->
            val at = lines.indexOfFirst { "recapCard(LibraryTab.$tab, head)" in it }
            assertTrue("$tab", at > 0)
            // The first row: right where its list opens, once its rows are ready.
            assertTrue("$tab: ${lines[at - 1]}", lines[at - 1].trimEnd().let { it.endsWith("{") || it.endsWith("->") || it.contains("return@") })
        }
        // Playlists and Books are bar items of their own too (PlaylistsPage, BooksPage): there the card is not drawn (Grok b-ui).
        listOf(LibraryTab.PLAYLISTS, LibraryTab.BOOKS).forEach { tab ->
            assertEquals("$tab", "if (inLibrary) {", lines[lines.indexOfFirst { "recapCard(LibraryTab.$tab, head)" in it } - 3].trim())
        }
        listOf(
            "LibraryTab.PLAYLISTS -> PlaylistsTab(ui, library, padding, reselect, sheets, inLibrary = true, head)",
            "LibraryTab.BOOKS -> BooksTab(library, padding, reselect, inLibrary = true, head)",
        ).forEach { assertTrue(it, library.contains(it)) }
        val card = source("InsightsMilestones.kt")
        // Changed on purpose (area council u4): Library reads the month's card before its first row shows (LibraryHead).
        assertTrue(library.contains("val head = rememberLibraryHead(ui.settings, opensOn)"))
        assertEquals(2, Regex(Regex.escape("val month = head.recap?.takeIf { tab == head.opensOn } ?: return")).findAll(library).count())
        // The month turns with the phone's day, so an app kept running across the 1st shows the new month's card (Grok b-ui).
        assertTrue(card.contains("val month = remember(today) { recapMonthOf(System.currentTimeMillis(), zone) }"))
        // The months are read again when a song is left out of Insights or let back in (IN4): a month whose plays all left
        // has no recap, so no card.
        assertTrue(card.contains("produceState<Pair<YearMonth, List<YearMonth>>?>(null, month, settings.library.leftOutOfInsights, open) {"))
        assertTrue(card.contains("value = if (open) month to withContext(Dispatchers.Default) { StatsGraph.stats(context).recaps(System.currentTimeMillis(), zone) } else value ?: (month to emptyList())"))
        // The month's answer is kept only once this month's own read is done (Grok, u4fix round 2): on the 1st the months
        // read last month are still shown, and a watch of them wrote their answer as the new month's.
        assertFalse(card.contains("snapshotFlow { months }"))
        val code = card.lines().map { it.trim() }.filterNot { it.startsWith("//") }
        val read = code.indexOf("value = if (open) month to withContext(Dispatchers.Default) { StatsGraph.stats(context).recaps(System.currentTimeMillis(), zone) } else value ?: (month to emptyList())")
        assertEquals(listOf("if (open) {", "val due = recapDue(month, value?.second.orEmpty(), seen)"), code.subList(read + 1, read + 3))
        // Each list is read for its month: on the 1st, last month's list still decides last month's card, never the new
        // month's, until this month's read is done (council round 3, Grok P3).
        assertTrue(card.contains("read != null -> RecapDue(read.first.takeIf { recapDue(it, read.second, seen) }?.toKotlinYearMonth())"))
        // Changed on purpose (IN2U): a tap played the month's story; again in KJB 4.2 (rp1, item 148): it opens the month's
        // recap page, which plays the story from its top.
        assertTrue(card.contains("nav.open(Page.MonthRecap(month.toString()))"))
        // On its own bar item Insights has no back arrow.
        assertTrue(source("AndroidShell.kt").contains("DockTab.INSIGHTS -> ListeningPage(Page.Listening, DockTab.INSIGHTS, root = true)"))
    }

    private fun source(name: String): String = File("src/main/java/app/lyrify/ui", name).readText()

    private companion object {
        const val MINUTE: Long = 60_000
    }
}
