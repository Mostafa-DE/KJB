package app.lyrify.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.library.Album
import app.lyrify.library.Artist
import app.lyrify.library.Genre
import app.lyrify.library.LibraryGraph
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.displayTitle
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.stats.InsightsCards
import app.lyrify.stats.InsightsPage
import app.lyrify.stats.ListeningPeriod
import app.lyrify.stats.PagePeriod
import app.lyrify.stats.RECAP_MIN_PLAYS
import app.lyrify.stats.SongPlays
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.Top
import app.lyrify.stats.WhenPlayed
import app.lyrify.stats.dayOf
import app.lyrify.stats.phoneCalendar
import app.lyrify.stats.whenPlayed
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Date

// Insights, grown out of Your listening (S1; KJB 3.2; redone in v4 after the approved mockup): its page, the "View all"
// of its top lists, Leave songs out of Insights, and what the library's screens show of plays (L1 places them): the
// rows' notes and Song info's plays lines. Its cards are in InsightsCards.kt and InsightsYou.kt, its story and pictures in InsightsStory.kt.

/** The period Insights and its top lists show: Month at first, then the one last picked while the app runs. */
private var shownPeriod by mutableStateOf(ListeningPeriod.MONTH)

/** Insights ([root]: on its own bottom bar item, without a back arrow), the "View all" of a top list, or the songs left out. */
@Composable
fun ListeningPage(page: Page.ListeningPages, root: Boolean = false) {
    val nav = LocalNavigator.current
    val back: () -> Unit = { nav.back() }
    when (page) {
        Page.Listening -> InsightsPage(back.takeUnless { root }, nav::open)
        is Page.TopList -> TopListPage(page.kind, page.month, back, nav::open)
        Page.InsightsLeftOut -> LeftOutPage(back)
        Page.CampRecaps -> CampRecapsPage(rememberPage(shownPeriod), stringResource(shownPeriod.named), back)
        is Page.MonthRecap -> RecapPage(page.month, back, nav::open)
    }
}

/**
 * Insights (the approved mockup, handoff/insights/preview-insights-v1.html): your story at the top and the period switch
 * under it, then the stories row, your time, For you (lane sg1), and a card for each thing the period has enough of
 * ([insightsCards]); each card arrives as it scrolls into view, and a new period swaps them in. With nothing heard in
 * the period, the empty state.
 */
@Composable
private fun InsightsPage(onBack: (() -> Unit)?, onOpen: (Page) -> Unit) {
    val period = shownPeriod
    val page = rememberPage(period)
    val settings = rememberSettings()
    val sheets = rememberSongSheets()
    val nav = LocalNavigator.current
    val list = rememberLazyListState()
    // The cards that came on screen, so none arrives twice; kept while the page is.
    val arrived = remember { HashSet<String>() }
    var picture by rememberSaveable { mutableStateOf<Picture?>(null) }
    var counting by rememberSaveable { mutableStateOf(false) }
    if (onBack == null) ReselectToTop(nav.state.reselectsOf(DockTab.INSIGHTS)) { list.animateScrollToItem(0) }
    val story = { nav.show(FullScreen.Story(period = period)) }
    ListeningFrame(
        stringResource(R.string.stats_title),
        onBack,
        actions = {
            StoryButton(story)
            var menu by remember { mutableStateOf(false) }
            Box {
                ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.menu_more), { menu = true })
                LyrifyMenu(menu, { menu = false }) {
                    MenuRow(stringResource(R.string.insights_story_play_yours), R.drawable.ic_play_arrow_fill, {
                        menu = false
                        story()
                    })
                    if (page?.cards?.time != null) {
                        MenuRow(stringResource(R.string.insights_share), R.drawable.ic_share, {
                            menu = false
                            picture = Picture.SUMMARY
                        })
                    }
                    MenuRow(stringResource(R.string.insights_leave_out), R.drawable.ic_visibility_off, {
                        menu = false
                        onOpen(Page.InsightsLeftOut)
                    }, detail = stringResource(R.string.insights_leave_out_line))
                    MenuRow(stringResource(R.string.insights_how_title), R.drawable.ic_info, {
                        menu = false
                        counting = true
                    })
                }
            }
        },
        below = { PeriodSwitch(period, page?.period) { shownPeriod = it } },
    ) { padding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding() + 4.dp, bottom = padding.calculateBottomPadding() + 28.dp)) {
            if (page == null) return@LazyColumn
            insightsCards(page, list, arrived, settings, onOpen, sheets::openSong, { picture = it }, reduced)
        }
    }
    picture?.let { kind -> page?.let { PictureSheet(kind, it, settings) { picture = null } } }
    if (counting) {
        HelpSheet(stringResource(R.string.insights_how_title), stringResource(R.string.insights_how_plays), stringResource(R.string.insights_how_time), stringResource(R.string.insights_private)) { counting = false }
    }
    SongSheetsHost(sheets)
}

/** A card of the Insights page, in the page's order ([insightsCardsOf]). */
enum class InsightsCardKind { STORIES, TIME, EMPTY, FOR_YOU, DAYS, CLOCK, ARTISTS, SONGS, ALBUMS, TASTE, HOW, MOMENTS, FOUND, FRIENDS, CAMP, LYRICS, SEARCHES, OUTPUTS, SPOKEN, LIBRARY, TRAITS, MILESTONES, PRIVATE }

/**
 * The cards [cards] shows, in the page's order (the approved mockup's), each only with enough behind it: no empty boxes.
 * The stories row follows its rings (this month's and this year's own time, the recaps), not the period's time; with no
 * time in the period, the empty state stands in for your time and For you.
 */
fun insightsCardsOf(cards: InsightsCards): List<InsightsCardKind> = buildList {
    if (cards.monthSoFar != null || cards.yearSoFar != null || cards.recaps.isNotEmpty()) add(InsightsCardKind.STORIES)
    if (cards.time != null) addAll(listOf(InsightsCardKind.TIME, InsightsCardKind.FOR_YOU)) else add(InsightsCardKind.EMPTY)
    if (cards.days != null) add(InsightsCardKind.DAYS)
    if (cards.clock != null) add(InsightsCardKind.CLOCK)
    if (cards.artists?.rows.orEmpty().isNotEmpty()) add(InsightsCardKind.ARTISTS)
    if (cards.songs?.rows.orEmpty().isNotEmpty()) add(InsightsCardKind.SONGS)
    if (cards.albums?.rows.orEmpty().isNotEmpty()) add(InsightsCardKind.ALBUMS)
    if (cards.taste != null) add(InsightsCardKind.TASTE)
    if (cards.how != null) add(InsightsCardKind.HOW)
    if (cards.moments.isNotEmpty()) add(InsightsCardKind.MOMENTS)
    if (cards.found != null || cards.comebacks.isNotEmpty() || cards.forgotten.isNotEmpty()) add(InsightsCardKind.FOUND)
    if (cards.friends?.matches.orEmpty().isNotEmpty()) add(InsightsCardKind.FRIENDS)
    if (cards.camp != null) add(InsightsCardKind.CAMP)
    if (cards.lyrics != null || cards.favourites != null) add(InsightsCardKind.LYRICS)
    if (cards.searches != null) add(InsightsCardKind.SEARCHES)
    if (cards.outputs != null || cards.playlists != null) add(InsightsCardKind.OUTPUTS)
    if (cards.spoken != null) add(InsightsCardKind.SPOKEN)
    if (cards.library != null) add(InsightsCardKind.LIBRARY)
    if (cards.traits.isNotEmpty()) add(InsightsCardKind.TRAITS)
    if (cards.milestones != null) add(InsightsCardKind.MILESTONES)
    add(InsightsCardKind.PRIVATE)
}

/**
 * The page's cards in the mockup's order, each only when its period has enough of it, each arriving as it scrolls in
 * ([Arriving]): the stories row, your time, For you, every day you listened, your day on a record, the top artists,
 * songs and albums, your taste, how you listen, moments, new to you, you and your friends, Camp, read along with new
 * favourites and your searches, where you listen with top playlists, books and podcasts, your library, your listening
 * type, milestones and badges, and where it all comes from. With nothing heard in the period, the empty state in place of the time.
 */
@Suppress("LongParameterList")
private fun LazyListScope.insightsCards(
    page: InsightsPage,
    list: LazyListState,
    arrived: MutableSet<String>,
    settings: Settings,
    onOpen: (Page) -> Unit,
    onSong: (SongRef) -> Unit,
    onPicture: (Picture) -> Unit,
    reduced: Boolean,
) {
    val cards = page.cards
    val period = page.period
    insightsCardsOf(cards).forEach { key ->
        item(key = key.name, contentType = key.name) {
            when (key) {
                InsightsCardKind.STORIES -> StoriesRow(page, rowMotion(reduced))
                InsightsCardKind.EMPTY -> EmptyState(EmptyArt.Icon(R.drawable.ic_bar_chart), stringResource(R.string.stats_empty_title), rowMotion(reduced), text = stringResource(R.string.stats_empty_text))
                InsightsCardKind.FOR_YOU -> ForYouInsights(rowMotion(reduced))
                InsightsCardKind.PRIVATE -> Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = rowMotion(reduced).padding(start = ScreenPadding + 8.dp, end = ScreenPadding + 8.dp, top = 20.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_lock), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 1.dp).size(18.dp))
                    Text(stringResource(R.string.insights_private), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // Each card arrives as it scrolls in; insightsCardsOf showed it only with its data.
                else -> Arriving(key.name, list, arrived, period.kind, rowMotion(reduced).padding(top = 12.dp)) {
                    when (key) {
                        InsightsCardKind.TIME -> cards.time?.let { YourTime(it, period) { onPicture(Picture.SUMMARY) } }
                        InsightsCardKind.DAYS -> cards.days?.let { EveryDay(it, period) }
                        InsightsCardKind.CLOCK -> cards.clock?.let { DayOnARecord(it) }
                        InsightsCardKind.ARTISTS -> cards.artists?.let { TopArtists(it, period, onOpen) }
                        InsightsCardKind.SONGS -> cards.songs?.let { TopSongs(it, settings, onOpen, onSong) }
                        InsightsCardKind.ALBUMS -> cards.albums?.let { TopAlbums(it, onOpen) { onPicture(Picture.ALBUMS) } }
                        InsightsCardKind.TASTE -> cards.taste?.let { YourTaste(it) }
                        InsightsCardKind.HOW -> cards.how?.let { HowYouListen(it, settings, onSong) }
                        InsightsCardKind.MOMENTS -> Moments(cards.moments, settings)
                        InsightsCardKind.FOUND -> NewToYou(cards.found, cards.comebacks, cards.forgotten, period, settings, onSong)
                        InsightsCardKind.FRIENDS -> cards.friends?.let { YouAndFriends(it, settings) }
                        InsightsCardKind.CAMP -> cards.camp?.let { CampTogether(it, settings, onSong) }
                        InsightsCardKind.LYRICS -> ReadAlongAndHearts(cards.lyrics, cards.favourites, period, settings)
                        InsightsCardKind.SEARCHES -> cards.searches?.let { YourSearches(it) }
                        InsightsCardKind.OUTPUTS -> WhereAndPlaylists(cards.outputs, cards.playlists, onOpen)
                        InsightsCardKind.SPOKEN -> cards.spoken?.let { BooksAndPodcasts(it) }
                        InsightsCardKind.LIBRARY -> cards.library?.let { YourLibrary(it, period, settings, onOpen) }
                        InsightsCardKind.TRAITS -> ListeningType(cards.traits)
                        InsightsCardKind.MILESTONES -> cards.milestones?.let { MilestonesAndBadges(it, period) }
                        InsightsCardKind.STORIES, InsightsCardKind.EMPTY, InsightsCardKind.FOR_YOU, InsightsCardKind.PRIVATE -> Unit
                    }
                }
            }
        }
    }
}

/** Play your story, in the top bar: a play icon in a ring of coral, gold and violet (the mockup's). */
@Composable
private fun StoryButton(onClick: () -> Unit) {
    val brand = LocalBrandColors.current
    ChromeIconButton(stringResource(R.string.insights_story_play_yours), onClick) {
        Canvas(Modifier.size(30.dp)) {
            drawCircle(Brush.sweepGradient(listOf(brand.highlight, HuddleGold, FriendColors[2], brand.highlight)), radius = size.minDimension / 2 - 1.5.dp.toPx(), style = Stroke(3.dp.toPx()))
        }
        Icon(painterResource(R.drawable.ic_play_arrow_fill), contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(16.dp))
    }
}

/**
 * The period switch under the title (the mockup's: an ink thumb that slides with a small overshoot), then the period's
 * days and what it is set against ([rangeText]), said again by TalkBack when it changes.
 */
@Composable
private fun PeriodSwitch(period: ListeningPeriod, shown: PagePeriod?, onPick: (ListeningPeriod) -> Unit) {
    val periods = listOf(R.string.stats_week, R.string.stats_month, R.string.stats_year, R.string.stats_all_time).map { stringResource(it) }
    Column(Modifier.padding(start = ScreenPadding, end = ScreenPadding, bottom = 10.dp)) {
        LyrifySegmented(periods, ListeningPeriod.entries.indexOf(period), { onPick(ListeningPeriod.entries[it]) }, ink = true)
        Text(
            shown?.takeIf { it.kind == period }?.let { rangeText(it) }.orEmpty(),
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, start = 4.dp, end = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/**
 * "Mon 23 Nov to Thu 26 Nov · against last week, up to now", "1 Jan to 26 Nov · against 2025, up to 26 Nov", "Since
 * 14 Feb 2025": the days [period] covers so far and what it is set against.
 */
@Composable
private fun rangeText(period: PagePeriod): String {
    val week = period.kind == ListeningPeriod.WEEK
    if (period.bounds == null) return stringResource(R.string.insights_range_all, dayText(period.firstDay, year = true))
    val days = stringResource(R.string.insights_range, dayText(period.firstDay, weekday = week), dayText(period.lastDay, weekday = week))
    if (period.before == null) return days
    val until = period.beforeUntil?.takeIf { period.going && !week }?.let { dayText(dayOf(it - 1, ZoneId.systemDefault()).date) }
    val against = when {
        until != null -> stringResource(R.string.insights_against_until, beforeName(period), until)
        period.going -> stringResource(R.string.insights_against_now, beforeName(period))
        else -> stringResource(R.string.insights_against, beforeName(period))
    }
    return stringResource(R.string.stats_row_line, days, against)
}

/** "View all" of one top list, for the period Insights shows, or for a month's recap ([month], "2026-10"). */
@Composable
private fun TopListPage(kind: TopKind, month: String?, onBack: () -> Unit, onOpen: (Page) -> Unit) {
    val recap = remember(month) { month?.let { runCatching { YearMonth.parse(it) }.getOrNull() } }
    val page = if (recap != null) rememberStats(recap) { context -> StatsGraph.stats(context).page(recap, System.currentTimeMillis(), phoneCalendar()) } else rememberPage(shownPeriod)
    val settings = rememberSettings()
    val sheets = rememberSongSheets()
    val tops = page?.let { topsOf(it.cards, kind) }.orEmpty()
    ListeningFrame(stringResource(kind.title), onBack) { padding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp)) {
            item(key = "head", contentType = "head") { Box(rowMotion(reduced)) { TopHead(recap?.let { monthText(it) } ?: stringResource(shownPeriod.named), tops.size) } }
            if (page != null && tops.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    EmptyState(EmptyArt.Icon(R.drawable.ic_bar_chart), stringResource(R.string.stats_empty_title), rowMotion(reduced), text = stringResource(R.string.stats_empty_text))
                }
            }
            // Prefixed: an artist named "head" or "empty" would take a fixed row's key, and two rows with one key crash the list.
            itemsIndexed(tops, key = { _, top -> "top ${keyOf(top)}" }, contentType = { _, _ -> "top" }) { i, top ->
                Box(rowMotion(reduced)) { TopRow(top, i + 1, settings, onOpen, sheets::openSong) }
            }
        }
    }
    SongSheetsHost(sheets)
}

/**
 * A month's recap (KJB 4.2, the approved mockup recap/preview-recap-v1.html, option A), opened by Library's recap card:
 * Your time with Play the story at its top, the top songs (Play your top 25) and artists as Insights draws them, whose
 * View all are the month's, then a few facts: the biggest day, your hour, the artists new to you and the longest run,
 * each when the month has it. A month without a recap (under [RECAP_MIN_PLAYS] plays, or none) says so, and points to
 * Insights. All of it worked out on the phone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecapPage(month: String, onBack: () -> Unit, onOpen: (Page) -> Unit) {
    val shown = remember(month) { runCatching { YearMonth.parse(month) }.getOrNull() }
    val page = rememberStats(month) { context -> shown?.let { StatsGraph.stats(context).page(it, System.currentTimeMillis(), phoneCalendar()) } }
    val recaps = rememberStats(RECAPS_KEY) { context -> StatsGraph.stats(context).recaps(System.currentTimeMillis(), ZoneId.systemDefault()) }
    val settings = rememberSettings()
    val sheets = rememberSongSheets()
    var picture by rememberSaveable { mutableStateOf<Picture?>(null) }
    val name = shown?.let { monthText(it) }.orEmpty()
    ListeningFrame(stringResource(R.string.insights_recap_title, name), onBack) { padding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding() + 4.dp, bottom = padding.calculateBottomPadding() + 28.dp)) {
            val cards = page?.cards ?: return@LazyColumn
            val months = recaps ?: return@LazyColumn
            if (shown !in months) {
                item(key = "none", contentType = "empty") {
                    val plays = cards.time?.totals?.plays ?: 0
                    EmptyState(
                        EmptyArt.Icon(R.drawable.ic_bar_chart),
                        stringResource(R.string.insights_recap_none_title, name),
                        rowMotion(reduced),
                        text = if (plays > 0) pluralStringResource(R.plurals.insights_recap_quiet_text, plays, plays, name, RECAP_MIN_PLAYS) else stringResource(R.string.insights_recap_none_text, name),
                        action = stringResource(R.string.insights_open),
                        onAction = { onOpen(Page.Listening) },
                    )
                }
                return@LazyColumn
            }
            // The top lists' View all show this month, not the period Insights shows.
            val openMonth = { open: Page -> onOpen(if (open is Page.TopList) open.copy(month = month) else open) }
            cards.time?.let { time -> item(key = "time", contentType = "time") { Box(rowMotion(reduced)) { YourTime(time, page.period) { picture = Picture.SUMMARY } } } }
            cards.songs?.takeIf { it.rows.isNotEmpty() }?.let { songs -> item(key = "songs", contentType = "songs") { Box(rowMotion(reduced).padding(top = 12.dp)) { TopSongs(songs, settings, openMonth, sheets::openSong) } } }
            cards.artists?.takeIf { it.rows.isNotEmpty() }?.let { artists -> item(key = "artists", contentType = "artists") { Box(rowMotion(reduced).padding(top = 12.dp)) { TopArtists(artists, page.period, openMonth) } } }
            item(key = "facts", contentType = "facts") {
                InsightsCard(rowMotion(reduced).padding(top = 12.dp)) {
                    CardHead(stringResource(R.string.insights_recap_facts))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 2) {
                        cards.days?.busiest?.let { RecapFact(R.drawable.ic_auto_awesome, stringResource(R.string.insights_fact_day), dayText(it.day, weekday = true), heardText(it.heardMs)) }
                        cards.clock?.let { RecapFact(R.drawable.ic_schedule, stringResource(R.string.insights_fact_hour), hourLabel(it.peak), stringResource(R.string.insights_fact_hour_line)) }
                        cards.found?.artists?.size?.takeIf { it > 0 }?.let { RecapFact(R.drawable.ic_explore, stringResource(R.string.insights_found_title), pluralStringResource(R.plurals.insights_fact_new_artists, it, it), stringResource(R.string.insights_fact_new_line)) }
                        cards.days?.longest?.let { RecapFact(R.drawable.ic_local_fire_department, stringResource(R.string.insights_fact_run), pluralStringResource(R.plurals.insights_fact_run_days, it.days, it.days), stringResource(R.string.insights_fact_run_line)) }
                    }
                }
            }
            item(key = "private", contentType = "private") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = rowMotion(reduced).padding(start = ScreenPadding + 8.dp, end = ScreenPadding + 8.dp, top = 20.dp)) {
                    Icon(painterResource(R.drawable.ic_lock), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 1.dp).size(18.dp))
                    Text(stringResource(R.string.insights_private), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    picture?.let { kind -> page?.let { PictureSheet(kind, it, settings) { picture = null } } }
    SongSheetsHost(sheets)
}

/** "View all" of Insights' Camp recaps: every recap of the [period] shown ([page]'s, newest first), each row drawn as it scrolls in. */
@Composable
internal fun CampRecapsPage(page: InsightsPage?, period: String, onBack: () -> Unit) {
    val camp = page?.cards?.camp
    val recaps = camp?.recaps.orEmpty()
    ListeningFrame(stringResource(R.string.insights_camp_recaps), onBack) { padding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp)) {
            item(key = "head", contentType = "head") { Box(rowMotion(reduced)) { TopHead(period, recaps.size) } }
            if (page != null && recaps.isEmpty()) {
                item(key = "empty", contentType = "empty") { EmptyState(EmptyArt.Icon(R.drawable.ic_local_fire_department), stringResource(R.string.stats_empty_title), rowMotion(reduced)) }
            }
            items(recaps, key = { "recap ${it.campId}" }, contentType = { "recap" }) { recap ->
                CampRecapRow(recap, camp?.names.orEmpty(), rowMotion(reduced).padding(horizontal = ScreenPadding + 4.dp))
            }
        }
    }
}

/** The months with a recap, read for the recap page as the card reads them. */
private const val RECAPS_KEY = "recaps"

/**
 * One of a recap's facts, two to a row (the whole row when it is the last one left alone): its kicker in coral, its
 * [value] big, and its [line]; one TalkBack stop.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowScope.RecapFact(@DrawableRes icon: Int, kicker: String, value: String, line: String) {
    Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp)).padding(10.dp).semantics(mergeDescendants = true) {}) {
        FactKicker(icon, kicker, LocalBrandColors.current.highlight)
        Text(value, style = FigureValue, color = MaterialTheme.colorScheme.onSurface)
        Text(line, style = FigureLabel, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Leave songs out of Insights (the page's menu): every song played that Insights count, hidden ones, those in Folders to
 * skip and podcast episodes too (a book's parts are the book's), the most played first, each with its plays and a switch;
 * one switched on leaves every card and story, and still plays and counts for Most played, Recently played and
 * Suggestions. A song is found again by the library after a move, so its switch stays on; the rows stay where they are.
 */
@Composable
private fun LeftOutPage(onBack: () -> Unit) {
    val ui = rememberLibraryUi() ?: return
    val context = LocalContext.current
    val change = rememberSettingsChange()
    val leftOut = ui.settings.library.leftOutOfInsights
    // Read once the library is there, and again when it changes, as Most played's rows are: while it loads there is none.
    val played by produceState<Map<String, SongPlays>?>(null, ui.library) { value = ui.library?.let { StatsGraph.stats(context).everySong() } }
    // Found by the resolver, which knows the songs the library's filters hide too.
    val songs = remember(ui.library, played) {
        ui.library?.let { library -> played?.values?.mapNotNull { plays -> library.resolver.find(plays.song)?.takeIf { library.bookOf(it.path) == null }?.let { it to plays.count } }?.sortedByDescending { it.second } }
    }
    val left = remember(ui.library, leftOut) { leftOut.mapTo(HashSet()) { ui.library?.resolver?.find(it)?.path ?: it.path } }
    ListeningFrame(stringResource(R.string.insights_leave_out), onBack) { padding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            item(key = "sentence", contentType = "sentence") {
                Text(
                    stringResource(R.string.insights_leave_out_sentence),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = rowMotion(reduced).padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 4.dp, bottom = 12.dp),
                )
            }
            if (songs?.isEmpty() == true) {
                item(key = "empty", contentType = "empty") {
                    EmptyState(EmptyArt.Icon(R.drawable.ic_bar_chart), stringResource(R.string.insights_leave_out_empty_title), rowMotion(reduced), text = stringResource(R.string.insights_leave_out_empty))
                }
            }
            items(songs.orEmpty(), key = { "song ${it.first.path}" }, contentType = { "row" }) { (song, plays) ->
                HiddenRow(
                    song,
                    ui.title(song),
                    rowMotion(reduced),
                    line = song.artist?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.stats_row_line, it, playsNote(plays)) } ?: playsNote(plays),
                    switch = song.path in left,
                ) {
                    val out = song.path !in left
                    // Once, by its path now: an entry kept under the path it had before a move goes too.
                    change { now ->
                        val others = now.library.leftOutOfInsights.filterNot { (ui.library?.resolver?.find(it)?.path ?: it.path) == song.path }
                        now.copy(library = now.library.copy(leftOutOfInsights = if (out) others + song.ref else others))
                    }
                }
            }
        }
    }
}

/**
 * A page's frame: its [title] with a back arrow, or Insights' own bar item's top bar without one ([onBack] null), with
 * its [actions] at the end and [below] under the line (Insights' period switch).
 */
@Composable
private fun ListeningFrame(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit = {},
    below: (@Composable () -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    PageFrame(
        topBar = { under, backdrop ->
            if (onBack == null) {
                MainTopBar(DockTab.INSIGHTS, under, backdrop, actions, below)
            } else {
                LyrifyTopBar(
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    under = under,
                    backdrop = backdrop,
                    navigation = { ChromeIconButton(R.drawable.ic_arrow_back, stringResource(R.string.check_back), onBack) },
                    actions = actions,
                    below = below,
                )
            }
        },
        content = content,
    )
}

/** A top list's name and length, a heading for TalkBack. */
@Composable
private fun TopHead(title: String, count: Int) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(start = ScreenPadding + 4.dp, end = 8.dp, top = 16.dp).heightIn(min = 48.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
        Text(formatCount(count), style = MaterialTheme.typography.labelLarge.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * One row of a top list: a song (opens its song sheet), an artist (opens their page) or an album (opens its page), each
 * with its time heard and its plays.
 */
@Composable
internal fun TopRow(top: Top<*>, rank: Int, settings: Settings, onOpen: (Page) -> Unit, onSong: (SongRef) -> Unit) {
    val time = listenedText(top.heardMs)
    when (val item = top.item) {
        is Song -> TopRowView(rank, displayTitle(item, settings.library), lineOf(item.artist, time), top.plays, SongArt(item.path), MaterialTheme.shapes.small, stringResource(R.string.stats_song_options), lengthMs = item.durationMs) {
            onSong(item.ref)
        }
        is Artist -> TopRowView(rank, item.name, time, top.plays, item.songs.firstOrNull()?.let { SongArt(it.path) }, CircleShape, stringResource(R.string.stats_open_artist)) {
            onOpen(Page.Artist(item.name))
        }
        is Album -> TopRowView(rank, item.title, lineOf(item.artist, time), top.plays, item.songs.firstOrNull()?.let { SongArt(it.path) }, MaterialTheme.shapes.small, stringResource(R.string.stats_open_album)) {
            onOpen(Page.Album(item.key))
        }
        is Genre -> TopRowView(rank, item.name, time, top.plays, item.songs.firstOrNull()?.let { SongArt(it.path) }, MaterialTheme.shapes.small, stringResource(R.string.insights_open_genre)) {
            onOpen(Page.Genre(item.name))
        }
    }
}

/**
 * One TalkBack stop: "1. Name, 12 plays", its content cleared (as NavRow's) so nothing is said twice; the cover is
 * decorative. A song's row ends its line with the song's length ([lengthMs]), which TalkBack says last.
 */
@Composable
internal fun TopRowView(rank: Int, title: String, line: String, plays: Int, cover: Any?, shape: Shape, openLabel: String, lengthMs: Long = 0, onClick: () -> Unit) {
    val description = listOfNotNull(stringResource(R.string.stats_row, rank, title, playsNote(plays)), lengthWords(lengthMs).ifEmpty { null }).joinToString(", ")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            // The press tints a pill inside the gutter, not a band across the screen.
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = openLabel, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .heightIn(min = 64.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        SongCover(cover, shape = shape)
        Column(Modifier.weight(1f).clearAndSetSemantics {}) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                SongLength(lengthMs, Modifier.padding(start = 8.dp))
            }
        }
        Text(formatCount(plays), style = MaterialTheme.typography.labelLarge.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp).clearAndSetSemantics {})
    }
}

/** "Name · 12 min", or the time alone without a name. */
@Composable
private fun lineOf(name: String?, time: String): String = name?.trim()?.takeIf(String::isNotEmpty)?.let { stringResource(R.string.stats_row_line, it, time) } ?: time

// What the library's screens show of plays (L1 places these)

/** Song info's plays lines: [plays] "Played 23 times" or "Not played yet", [lastPlayed] as [lastPlayedText] says it. */
@Immutable
data class PlaysInfo(val plays: String, val lastPlayed: String)

/** [song]'s plays as Song info shows them, again whenever a play is written; null while they load. */
@Composable
fun songPlaysInfo(song: SongRef): PlaysInfo? {
    val context = LocalContext.current
    val written by remember(context) { StatsGraph.counter(context).written }.collectAsState()
    val loaded by produceState<Loaded?>(null, song, written) { value = Loaded(song, StatsGraph.stats(context).plays(song)) }
    val plays = loaded?.takeIf { it.song == song } ?: return null
    val count = plays.plays?.count ?: 0
    return PlaysInfo(
        plays = if (count == 0) stringResource(R.string.stats_not_played) else pluralStringResource(R.plurals.stats_played_times, count, formatCount(count)),
        lastPlayed = lastPlayedText(plays.plays?.lastPlayedAt),
    )
}

private class Loaded(val song: SongRef, val plays: SongPlays?)

/** "12 plays": Most played's note on a row. */
@Composable
fun playsNote(count: Int): String = pluralStringResource(R.plurals.stats_plays, count, formatCount(count))

/** When a song was last played: "Today 14:05", "Yesterday", "3 days ago", its date, or "Never" (Song info, Recently played). */
@Composable
fun lastPlayedText(at: Long?): String = when (val played = whenPlayed(at, System.currentTimeMillis(), ZoneId.systemDefault())) {
    WhenPlayed.Never -> stringResource(R.string.stats_never)
    is WhenPlayed.Today -> stringResource(R.string.stats_today, DateFormat.getTimeFormat(LocalContext.current).format(Date(played.at)))
    WhenPlayed.Yesterday -> stringResource(R.string.stats_yesterday)
    is WhenPlayed.DaysAgo -> pluralStringResource(R.plurals.stats_days_ago, played.days, played.days)
    is WhenPlayed.OnDate -> dateText(played.at)
}

/** A day as Song info shows it, in the phone's language ("4 Nov 2026"): the last play's, and the date added. */
@Composable
fun dateText(at: Long): String =
    DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_YEAR)

/** Listening time as the pages say it: "42 min", "3 h 20 min". */
@Composable
fun listenedText(ms: Long): String {
    val time = listenedTime(ms)
    return if (time.hours == 0) {
        stringResource(R.string.stats_minutes, formatCount(time.minutes))
    } else {
        stringResource(R.string.stats_hours, formatCount(time.hours), formatCount(time.minutes))
    }
}

// The data behind them

/**
 * [period]'s Insights page as of now, read again whenever a play or a book's is written, the library or Favourites
 * change, or the day turns (a period may end at midnight while the page is open); the last one read meanwhile, null
 * until the first.
 */
@Composable
private fun rememberPage(period: ListeningPeriod): InsightsPage? = rememberStats(period) { context ->
    StatsGraph.stats(context).page(period, System.currentTimeMillis(), phoneCalendar())
}

/**
 * What [read] gives for [key], read only while it shows (its layer on its way to the screen or on it, the app on
 * screen): at once, then again at most every [REREAD_MS] as plays or a book's are written, and at once when the
 * library or Favourites change or the day turns. PlayStats reads off the main thread, only what changed.
 */
@Composable
internal fun <T> rememberStats(key: Any, read: suspend (Context) -> T): T? {
    val context = LocalContext.current
    val library by remember(context) { LibraryGraph.repository(context).state }.collectAsState()
    val playlists by remember(context) { LibraryGraph.playlists(context).state }.collectAsState(null)
    val today = rememberToday()
    val shown = LocalLayerHeaded.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val value by produceState<T?>(null, key, library, playlists?.favouriteSongs, today, shown) {
        if (!shown) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            StatsGraph.writes(context).conflate().collect {
                value = read(context)
                delay(REREAD_MS)
            }
        }
    }
    return value
}

/** The phone's date, turning just after its midnight ([dayOf]): Insights' figures and the recap card's month. */
@Composable
internal fun rememberToday(): LocalDate {
    val today by produceState(dayOf(System.currentTimeMillis(), ZoneId.systemDefault()).date) {
        while (true) {
            val now = System.currentTimeMillis()
            delay((dayOf(now, ZoneId.systemDefault()).nextStart - now).coerceAtLeast(0) + MIDNIGHT_MARGIN_MS)
            value = dayOf(System.currentTimeMillis(), ZoneId.systemDefault()).date
        }
    }
    return today
}

/** The settings now; the defaults while they are read (here, and Suggestions' screens and sheets). */
@Composable
internal fun rememberSettings(): Settings {
    val context = LocalContext.current
    val settings by remember(context) { Lyrify.settings(context).settings }.collectAsState(Settings())
    return settings
}

private fun topsOf(cards: InsightsCards, kind: TopKind): List<Top<*>> = when (kind) {
    TopKind.SONGS -> cards.songs?.rows.orEmpty().map { it.top }
    TopKind.ARTISTS -> cards.artists?.rows.orEmpty().map { it.top }
    TopKind.ALBUMS -> cards.albums?.rows.orEmpty().map { it.top }
    TopKind.GENRES -> cards.taste?.genres.orEmpty()
}

private fun keyOf(top: Top<*>): String = when (val item = top.item) {
    is Song -> item.path
    is Artist -> item.name
    is Album -> item.key
    is Genre -> item.name
    else -> item.toString()
}

private val TopKind.title: Int
    get() = when (this) {
        TopKind.SONGS -> R.string.stats_top_songs
        TopKind.ARTISTS -> R.string.stats_top_artists
        TopKind.ALBUMS -> R.string.stats_top_albums
        TopKind.GENRES -> R.string.insights_top_genres
    }

/** "This week", "This month", "This year", "All time". */
internal val ListeningPeriod.named: Int
    get() = when (this) {
        ListeningPeriod.WEEK -> R.string.stats_this_week
        ListeningPeriod.MONTH -> R.string.stats_this_month
        ListeningPeriod.YEAR -> R.string.stats_this_year
        ListeningPeriod.ALL_TIME -> R.string.stats_all_time
    }

/** Listening time in whole hours and minutes. */
data class ListenedTime(val hours: Int, val minutes: Int)

/** [ms] rounded to whole minutes, then split into hours and minutes. */
fun listenedTime(ms: Long): ListenedTime {
    val minutes = (ms.coerceIn(0, Long.MAX_VALUE / 2) + MINUTE_MS / 2) / MINUTE_MS
    return ListenedTime((minutes / 60).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), (minutes % 60).toInt())
}

/** Insights read again at most this often while plays are written (one about every 15 s while music plays). */
private const val REREAD_MS: Long = 3_000

/** How many rows of a top list Insights shows before "View all". */
const val TOP_SHOWN: Int = 5

/** A top list's first [TOP_SHOWN] rows, and whether it has more ("View all"). */
fun <T> topPreview(list: List<T>): Pair<List<T>, Boolean> = list.take(TOP_SHOWN) to (list.size > TOP_SHOWN)

private const val MINUTE_MS: Long = 60_000

/** A moment past midnight, so the new day is surely there. */
private const val MIDNIGHT_MARGIN_MS: Long = 1_000
