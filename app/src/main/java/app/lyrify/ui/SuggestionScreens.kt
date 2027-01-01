package app.lyrify.ui

import android.Manifest
import android.content.Context
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.library.Library
import app.lyrify.library.SongRef
import app.lyrify.player.OWN_QUEUE_KEY
import app.lyrify.player.Queue
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.settings.SuggestionSettings
import app.lyrify.sound.SoundAnalysis
import app.lyrify.stats.ON_REPEAT_FROM
import app.lyrify.stats.OnRepeat
import app.lyrify.stats.StatsGraph
import app.lyrify.suggestions.Basis
import app.lyrify.suggestions.ForYou
import app.lyrify.suggestions.HealthNow
import app.lyrify.suggestions.MoreLike
import app.lyrify.suggestions.Pick
import app.lyrify.suggestions.Reason
import app.lyrify.suggestions.Seed
import app.lyrify.suggestions.Suggestions
import app.lyrify.suggestions.SuggestionsGraph
import app.lyrify.suggestions.WEEKLY_FIRST_PLAYS
import app.lyrify.suggestions.WeeklyMix
import app.lyrify.suggestions.kept
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaDayOfWeek
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinDayOfWeek
import org.jetbrains.compose.resources.stringResource

// Suggestions' pages (SG1, the approved mockup suggest/preview-suggestions-v2.html): For you (the Library card, its page
// and the Insights section), More like this, Settings > Suggestions, Never suggest and Suggestions health. The mark, the
// reasons, Why this? and the player's and Up next's parts are in SuggestionSheets.kt.

/** The app's one [Suggestions]. */
@Composable
internal fun rememberSuggestions(): Suggestions {
    val context = LocalContext.current
    return remember(context) { SuggestionsGraph.suggestions(context) }
}

// For you

/** For you plays as one list, "From For you"; its key says which list it was, by when it was made ([ForYou.at]). */
@Composable
private fun forYouSource(at: Long?): QueueSource = QueueSource(SourceKind.SUGGESTIONS, listOfNotNull(FOR_YOU_KEY, at).joinToString(" "), stringResource(R.string.suggest_for_you))

private const val FOR_YOU_KEY = "for-you"

/** For you's pages drawn now, one on its way off the screen too ([rememberForYou]). Main thread only. */
internal var forYouPages = 0
    private set

/**
 * For you; null while it is worked out. Read only while its layer is drawn ([LocalLayerDrawn]) and the app is on screen.
 * The list on screen is never replaced: from its first look on, this keeps to the list it shows, also when another For you
 * drawn beside it (under a back swipe) made a newer one. As a play ends, a song is held out or the library is read again,
 * its songs only leave it (one comes back by Undo), and a line goes, or says its number anew, or more of an artist where it
 * said new. A new one comes at the first look, as this comes on screen, also from under a page, or the app comes back; but
 * the newest there is as it comes back from For you's own page, which had the list on it ([fromForYou]: noted before the
 * look, as Insights' stats may outlast that page), and as the phone turns. The songs heard since bring none while For you's
 * page is on a tab's stack (but for that page's own opening), nor while For you plays, its queue's last song too, or
 * waits at a song of its own before that one. The list of a first look is noted as looked at once, as soon as [own] (null: the
 * root) of [tab] is on screen ([shows]); the newest is not, unless the phone turned before that.
 */
@Composable
private fun rememberForYou(library: Library?, settings: SuggestionSettings, tab: DockTab, own: Page? = null, fromForYou: Kept<Boolean>? = null): ForYou? {
    val page = own == Page.ForYou
    val suggestions = rememberSuggestions()
    val context = LocalContext.current
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val nav = LocalNavigator.current
    val player = LocalUiGraph.current.player
    val shown = LocalLayerDrawn.current
    val songs by rememberUpdatedState(library?.let { Triple(it, settings.never, settings.notNow) })
    var opened by rememberSaveable { mutableStateOf(!page) }
    var turned by rememberSaveable { mutableStateOf(false) }
    // A new list nobody has looked at yet: a view covers it, another tab or page shows, or it is on its way off or only seen under a back swipe.
    var unseen by rememberSaveable { mutableStateOf(false) }
    // A first look's list is still to come, so a turned phone has none to keep.
    var asking by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { turned = shown && !asking && activity?.isChangingConfigurations == true }
    if (page) {
        DisposableEffect(Unit) {
            forYouPages++
            onDispose { forYouPages-- }
        }
    }
    return produceState<ForYou?>(null, shown) {
        if (!shown) {
            unseen = false
            return@produceState
        }
        var before = turned || (!page && forYouPages > 0) || fromForYou?.value == true
        turned = false
        fromForYou?.value = false
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val newest = before
            before = false
            asking = !newest
            var list: ForYou? = null
            merge(StatsGraph.counter(context).closed, snapshotFlow { songs }).collect {
                val open = nav.state.stacks.values.flatten().count { it.page == Page.ForYou } > if (opened) 0 else 1
                val plays = player.ui.value?.run {
                    queue.source.kind == SourceKind.SUGGESTIONS && queue.source.key.startsWith(FOR_YOU_KEY) && item.sourceIndex != null && (playing || item.uid != queue.items.last().uid)
                }
                val now = list?.let { suggestions.stillForYou(it) } ?: suggestions.forYou(stays = open || plays == true, newest = newest)
                if (page) {
                    suggestions.showWithFacts(weekly = false, now.picks, now.at, shown = value?.takeIf { it.at == now.at && it.day == now.day }) { value = now.copy(picks = it) }
                } else {
                    value = now
                }
                opened = true
                // Without a day the library or the plays couldn't be read, so there is no list to keep to yet.
                if (list == null && now.day != null) {
                    asking = false
                    if (!newest) unseen = true
                    if (unseen) launch {
                        snapshotFlow { nav.state.shows(tab, own) }.first { it }
                        val there = value.orEmpty()
                        // The card and Insights' row show the covers on their tile alone.
                        val covers = if (page) emptyList() else mosaicCovers(there.map { it.song.ref })
                        suggestions.looked(weekly = false, if (page) there else there.filter { it.song.ref in covers })
                        unseen = false
                    }
                }
                list = now.takeIf { it.day != null }
            }
        }
    }.value
}

/** Whether [page] (null: the root) of [tab], the one this composition is on, is on screen for a look to count: that tab shows, no view covers it, and it is neither on its way off nor only seen under a back swipe. */
private fun NavState.shows(tab: DockTab, page: Page?): Boolean = views.isEmpty() && this.tab == tab && pages.lastOrNull() == page

/** [look] at once and as each play ends, while the app is on screen; one that ends during the first look is not missed. */
internal suspend fun Lifecycle.asPlaysEnd(context: Context, look: suspend () -> Unit) = repeatOnLifecycle(Lifecycle.State.STARTED) {
    StatsGraph.counter(context).closed.onSubscription { look() }.collect { look() }
}

/** The Weekly mix plays as one list, "From Weekly mix". */
@Composable
private fun weeklySource(): QueueSource = QueueSource(SourceKind.SUGGESTIONS, WEEKLY_KEY, stringResource(R.string.suggest_weekly))

private const val WEEKLY_KEY = "weekly-mix"

private const val MORE_LIKE_KEY = "more-like"

/**
 * Why the song at [path] is in the list of suggestions [source] plays, or its New queue was made from: the reason the list's
 * page has, without what the plays say of it there ([Pick.fact]); null when nothing stood out, it is there no more, or its
 * reason is not known (More like this from a KJB before 4.7.2, which did not keep its parts; a For you kept no more).
 */
internal suspend fun Suggestions.listReason(source: QueueSource, library: Library, path: String): Reason? = when (val list = source.key.replace(OWN_QUEUE_KEY, "")) {
    WEEKLY_KEY -> keptReason(weekly = true, path, at = null)
    else -> {
        if (list.startsWith(FOR_YOU_KEY)) return keptReason(weekly = false, path, list.substringAfter(' ', "").toLongOrNull())
        val (kind, parts, key) = list.removePrefix("$MORE_LIKE_KEY ").split(' ', limit = 3).takeIf { it.size == 3 } ?: return null
        val bases = parts.split(',').map { name -> Basis.entries.firstOrNull { it.name == name } ?: return null }.toSet()
        val seed = SeedKind.entries.firstOrNull { it.name == kind }?.let { seedOf(it, key, library) }
        seed?.let { moreLike(it, bases).picks.firstOrNull { pick -> pick.song.path == path }?.reason }
    }
}

/**
 * Whether the list of suggestions [queue] plays leaves out the songs just heard: For you, and the Weekly mix kept now, but
 * for one made after a quiet week. False for an older mix, as nothing says how it was made.
 */
internal suspend fun Suggestions.leavesOutHeard(queue: Queue): Boolean {
    val list = queue.source.key.replace(OWN_QUEUE_KEY, "")
    return list.startsWith(FOR_YOU_KEY) || (list == WEEKLY_KEY && weeklyLeavesOutHeard(queue))
}

/** On Repeat plays as a list of its own, as Insights' top songs do: the user's own plays, not a suggestion. */
@Composable
private fun onRepeatSource(): QueueSource = QueueSource(SourceKind.PICKED, ON_REPEAT_KEY, stringResource(R.string.suggest_on_repeat))

private const val ON_REPEAT_KEY = "on-repeat"

/**
 * This week's mix; null while it is worked out. Read again as each play ends (how many of its songs were played), while
 * the app is on screen, as the day turns (a new mix on the mix day), and as the songs held out or the mix day change.
 * [looked]: its songs show, so somebody looks at them. [page]: for its own page, whose rows may have a fact.
 */
@Composable
internal fun rememberWeekly(library: Library?, settings: SuggestionSettings?, looked: Boolean = false, page: Boolean = false): WeeklyMix? {
    val suggestions = rememberSuggestions()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val today = rememberToday()
    return produceState<WeeklyMix?>(null, library, settings?.never, settings?.notNow, settings?.adventure, settings?.weeklyDay, today, looked) {
        if (library != null) lifecycle.asPlaysEnd(context) {
            val mix = suggestions.weekly()
            if (page && mix is WeeklyMix.Made) {
                suggestions.showWithFacts(weekly = true, mix.picks, made = mix.made, shown = (value as? WeeklyMix.Made)?.takeIf { it.made == mix.made }?.picks) { value = mix.copy(picks = it) }
            } else {
                value = mix
            }
            if (looked) (mix as? WeeklyMix.Made)?.let { suggestions.looked(weekly = true, it.picks) }
        }
    }.value
}

/**
 * On Repeat today, its songs under their paths in [library] now, a hidden one left out as Most played leaves it; null
 * while it is worked out. The same all day, so it is read again only as the day turns or the library changes.
 */
@Composable
internal fun rememberOnRepeat(library: Library?): OnRepeat? {
    val context = LocalContext.current
    val today = rememberToday()
    return produceState<OnRepeat?>(null, library, today) {
        val shown = library ?: return@produceState
        val repeat = Lyrify.plays(context).onRepeat(System.currentTimeMillis(), TimeZone.currentSystemDefault())
        value = repeat.copy(songs = repeat.songs.mapNotNull { played -> shown.resolver.find(played.song)?.takeIf(shown::shows)?.let { played.copy(song = it.ref) } })
    }.value
}

/** The line under Weekly mix in Playlists: its songs and the day it was made, or when the first one comes. */
@Composable
internal fun weeklyLine(weekly: WeeklyMix?): String =
    when (weekly) {
        is WeeklyMix.Made -> listOf(
            pluralStringResource(R.plurals.lib_songs, weekly.picks.size, weekly.picks.size),
            DateUtils.formatDateTime(LocalContext.current, weekly.made.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY),
        ).joinToString(" · ")
        is WeeklyMix.Waiting -> stringResource(R.string.suggest_weekly_first, weekdayText(weekly.next))
        null -> ""
    }

/** The line under On Repeat in Playlists: its songs, or how many it has so far. */
@Composable
internal fun onRepeatLine(repeat: OnRepeat?): String =
    when {
        repeat == null -> ""
        repeat.ready -> listOf(pluralStringResource(R.plurals.lib_songs, repeat.songs.size, repeat.songs.size), stringResource(R.string.suggest_last_30_days)).joinToString(" · ")
        repeat.played -> pluralStringResource(R.plurals.suggest_so_far, repeat.songs.size, repeat.songs.size)
        else -> stringResource(R.string.suggest_on_repeat_none_title)
    }

/** Favourites' card in Built for you, at the top of Songs: how many favourite songs ("120 songs", or "None yet"), and the page it opens. */
data class FavouritesRow(val line: ToolLine, val page: Page)

fun favouritesRow(songs: Int): FavouritesRow = FavouritesRow(
    if (songs > 0) ToolLine.Count(R.plurals.lib_songs, songs) else ToolLine.Text(R.string.lib_none_yet),
    Page.BuiltIn(BuiltInList.FAVOURITES),
)

/** [day]'s weekday in the phone's language: "Monday". */
@Composable
internal fun weekdayText(day: LocalDate): String =
    DateUtils.formatDateTime(LocalContext.current, day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(), DateUtils.FORMAT_SHOW_WEEKDAY)

/**
 * Built for you at the top of Library (KJB 4.2, the approved mockup recap/preview-recap-v1.html, option B; compact cards
 * since fx7, the owner after r5): For you, the Weekly mix, On Repeat and Favourites as [ShelfCard]s in a row that scrolls
 * sideways from the page's start margin, a card that is left out leaving no room. A card opens its list and its art
 * plays it. For you's Play and Hide (a long press, or TalkBack's action) hide it until tomorrow, the Weekly
 * mix's until the next mix, as For you's card did; before the first mix it counts up to it. On Repeat stays, counting up
 * to its first 5 songs. Favourites stays, with how many songs it has ([favouritesRow]). For you is left out while it is
 * off (its page's menu) or has no mix, the Weekly mix while it is off (Settings > Suggestions) or hidden.
 */
@Composable
internal fun BuiltForYouShelf(ui: LibraryUi) {
    val nav = LocalNavigator.current
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val store = rememberSettingsStore()
    // A card goes once hidden; what hides it, and Hide's message, outlive it (as LibraryHiding.kt's rows do).
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val playback = rememberPlayback()
    val settings = ui.settings.suggestions
    val weekly = rememberWeekly(ui.library, settings)
    val repeat = rememberOnRepeat(ui.library)
    val today = rememberToday().toJavaLocalDate()
    val now = System.currentTimeMillis()
    // Hidden, it isn't looked at: it comes back with the new day's list, not with the one it went with.
    val forYou = if (settings.forYouCard && settings.forYouHiddenUntil?.let { now < it } != true) rememberForYou(ui.library, settings, DockTab.LIBRARY) else null
    val picks = forYou.orEmpty()
    val forYouSource = forYouSource(forYou?.at)
    val weeklySource = weeklySource()
    val onRepeatSource = onRepeatSource()
    // On Library's tabs a sideways finger on the row scrolls it, and turns the tab only at its ends (LocalSidewaysRows).
    val list = rememberLazyListState()
    val rows = LocalSidewaysRows.current
    DisposableEffect(rows, list) { onDispose { rows?.remove(list) } }
    // Favourites shows at once and the mixes as they are worked out, before it: at its start the row stays at its start,
    // instead of keeping the card it showed first in view (a lazy row's way with keys).
    SideEffect { if (!list.canScrollBackward) list.requestScrollToItem(0) }
    Column(Modifier.padding(bottom = 4.dp)) {
        ListHeading(stringResource(R.string.lib_built_for_you), top = 0.dp, height = 36.dp)
        LazyRow(
            Modifier.onGloballyPositioned { rows?.set(list, it.boundsInWindow()) },
            state = list,
            contentPadding = PaddingValues(horizontal = ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (picks.isNotEmpty()) {
                item(key = "for you", contentType = "card") {
                    val refs = picks.map { it.song.ref }
                    ShelfCard(
                        stringResource(R.string.suggest_for_you),
                        stringResource(R.string.suggest_for_you_tile),
                        onOpen = { nav.open(Page.ForYou) },
                        // Play hides the card until tomorrow too: its list is playing (user 2026-11-22).
                        onPlay = {
                            playback.play(refs, 0, forYouSource)
                            scope.launch { store.update { it.copy(suggestions = it.suggestions.hiddenTillTomorrow(ZonedDateTime.now())) } }
                        },
                        onHide = {
                            scope.launch {
                                store.update { it.copy(suggestions = it.suggestions.hiddenTillTomorrow(ZonedDateTime.now())) }
                                toasts.show(Toast(resources.getString(R.string.suggest_hidden_till_tomorrow), R.drawable.ic_explore))
                            }
                        },
                    ) { MosaicTile(refs, corner = SHELF_CORNER) }
                }
            }
            when (val mix = weekly?.takeIf { settings.weeklyMix && settings.weeklyHiddenUntil?.let { now < it } != true }) {
                is WeeklyMix.Made -> item(key = "weekly mix", contentType = "card") {
                    val refs = mix.picks.map { it.song.ref }
                    ShelfCard(
                        stringResource(R.string.suggest_weekly),
                        when {
                            mix.made != today -> pluralStringResource(R.plurals.suggest_weekly_played, mix.picks.size, mix.played, mix.picks.size)
                            mix.quiet -> stringResource(R.string.suggest_weekly_quiet_tile)
                            else -> pluralStringResource(R.plurals.suggest_weekly_new, mix.picks.size, mix.picks.size)
                        },
                        new = mix.made == today,
                        onOpen = { nav.open(Page.WeeklyMix) },
                        onPlay = {
                            playback.play(refs, 0, weeklySource)
                            scope.launch { store.update { it.copy(suggestions = it.suggestions.hiddenTillNextMix(mix.next, ZoneId.systemDefault())) } }
                        },
                        onHide = {
                            scope.launch {
                                store.update { it.copy(suggestions = it.suggestions.hiddenTillNextMix(mix.next, ZoneId.systemDefault())) }
                                toasts.show(Toast(resources.getString(R.string.suggest_hidden_till_next_mix), R.drawable.ic_calendar_month))
                            }
                        },
                    ) { MosaicTile(refs, corner = SHELF_CORNER) }
                }
                is WeeklyMix.Waiting -> item(key = "weekly mix", contentType = "card") {
                    val count = stringResource(R.string.suggest_of, mix.plays.coerceAtMost(WEEKLY_FIRST_PLAYS), WEEKLY_FIRST_PLAYS)
                    ShelfCard(
                        stringResource(R.string.suggest_weekly),
                        stringResource(R.string.suggest_weekly_first, weekdayText(mix.next)),
                        waiting = count,
                        onOpen = { nav.open(Page.WeeklyMix) },
                    ) { ShelfCount(R.drawable.ic_calendar_month, count) }
                }
                null -> {}
            }
            if (repeat != null) {
                item(key = "on repeat", contentType = "card") {
                    if (repeat.ready) {
                        val refs = repeat.songs.map { it.song }
                        ShelfCard(
                            stringResource(R.string.suggest_on_repeat),
                            stringResource(R.string.suggest_last_30_days),
                            onOpen = { nav.open(Page.OnRepeat) },
                            onPlay = { playback.play(refs, 0, onRepeatSource) },
                        ) { MosaicTile(refs, corner = SHELF_CORNER) }
                    } else {
                        val count = stringResource(R.string.suggest_of, repeat.songs.size, ON_REPEAT_FROM)
                        ShelfCard(
                            stringResource(R.string.suggest_on_repeat),
                            stringResource(R.string.suggest_on_repeat_filling),
                            waiting = count,
                            onOpen = { nav.open(Page.OnRepeat) },
                        ) { ShelfCount(R.drawable.ic_repeat, count) }
                    }
                }
            }
            item(key = "favourites", contentType = "card") {
                val row = favouritesRow(remember(ui.library, ui.playlists) { ui.library?.listed(ui.playlists.favouriteSongs).orEmpty().size })
                ShelfCard(stringResource(R.string.lib_favourites), row.line.text(), onOpen = { nav.open(row.page) }) { BuiltInTile(BuiltInList.FAVOURITES, corner = SHELF_CORNER) }
            }
        }
    }
}

/**
 * A card of Built for you (fx7, the owner after r5: the section still took too much of Library): its 48 dp [art] with
 * [new]'s pill and, with [onPlay], a small Play on it, then its [name] and its [line] on one line each; 64 dp tall at
 * font 1.0, taller at a larger font, as wide as its words from 168 to 220 dp. A tap on the art plays it ([onPlay]),
 * anywhere else opens it ([onOpen]); with [onHide] a long press offers Hide. One TalkBack stop with its words ([waiting]:
 * "8 of 20" while its list fills up), Play and Hide its actions.
 */
@Composable
internal fun LazyItemScope.ShelfCard(
    name: String,
    line: String,
    waiting: String? = null,
    new: Boolean = false,
    onOpen: () -> Unit,
    onPlay: (() -> Unit)? = null,
    onHide: (() -> Unit)? = null,
    art: @Composable () -> Unit,
) {
    val brand = LocalBrandColors.current
    val hide = stringResource(R.string.suggest_hide)
    val play = stringResource(R.string.insights_play_song, name)
    val words = listOfNotNull(name, stringResource(R.string.suggest_new).takeIf { new }, waiting, line).joinToString(", ")
    var menu by remember { mutableStateOf(false) }
    Box(rowMotion(LocalReducedMotion.current)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .widthIn(min = 168.dp, max = 220.dp)
                .heightIn(min = 64.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .combinedClickable(role = Role.Button, onLongClick = onHide?.let { { menu = true } }, onClick = onOpen)
                .semantics(mergeDescendants = true) {
                    contentDescription = words
                    customActions = listOfNotNull(
                        onPlay?.let { CustomAccessibilityAction(play) { it(); true } },
                        onHide?.let { CustomAccessibilityAction(hide) { it(); true } },
                    )
                }
                .padding(start = 8.dp, top = 8.dp, end = 12.dp, bottom = 8.dp),
        ) {
            // The art is Play's 48 dp target, a long press on it Hide's as on the rest; TalkBack has Play as the card's
            // action instead of a stop of its own.
            Box(
                if (onPlay == null) {
                    Modifier.size(48.dp)
                } else {
                    Modifier.size(48.dp).clip(RoundedCornerShape(SHELF_CORNER)).combinedClickable(role = Role.Button, onLongClick = onHide?.let { { menu = true } }, onClick = onPlay).semantics { hideFromAccessibility() }
                },
            ) {
                art()
                if (new) {
                    // In labelSmall's size at any font, as the art's picture is (the card's own words grow).
                    Text(
                        stringResource(R.string.suggest_new),
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = with(LocalDensity.current) { MaterialTheme.typography.labelSmall.fontSize.value.dp.toSp() },
                        lineHeight = with(LocalDensity.current) { MaterialTheme.typography.labelSmall.lineHeight.value.dp.toSp() },
                        fontWeight = FontWeight.SemiBold,
                        color = brand.suggestionContainer,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.TopStart).padding(2.dp).background(brand.suggestion, CircleShape).padding(horizontal = 5.dp).clearAndSetSemantics {},
                    )
                }
                if (onPlay != null) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.align(Alignment.BottomEnd).padding(2.dp).size(20.dp).background(brand.suggestion, CircleShape)) {
                        Icon(painterResource(R.drawable.ic_play_arrow_fill), contentDescription = null, tint = brand.suggestionContainer, modifier = Modifier.size(14.dp))
                    }
                }
            }
            Column {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
            }
        }
        LyrifyMenu(expanded = menu, onDismiss = { menu = false }) {
            MenuRow(hide, R.drawable.ic_visibility_off, {
                menu = false
                onHide?.invoke()
            })
        }
    }
}

/**
 * A Built for you card's art while its list fills up: its [icon] and [count] ("8 of 20") on suggestions' teal, the count
 * in labelSmall's size at any font, as the art's picture is, or as much smaller as it must be to fit.
 */
@Composable
private fun ShelfCount(@DrawableRes icon: Int, count: String) {
    val brand = LocalBrandColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(SHELF_CORNER)).background(brand.suggestionContainer).padding(horizontal = 2.dp).clearAndSetSemantics {},
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = brand.suggestion, modifier = Modifier.size(16.dp))
        Text(
            count,
            style = MaterialTheme.typography.labelSmall,
            lineHeight = with(LocalDensity.current) { MaterialTheme.typography.labelSmall.lineHeight.value.dp.toSp() },
            fontWeight = FontWeight.SemiBold,
            color = brand.suggestion,
            maxLines = 1,
            autoSize = with(LocalDensity.current) { TextAutoSize.StepBased(minFontSize = SHELF_COUNT_SMALLEST.toSp(), maxFontSize = MaterialTheme.typography.labelSmall.fontSize.value.dp.toSp()) },
        )
    }
}

/** A Built for you card's art's corners, inside the card's 16 dp. */
private val SHELF_CORNER = 10.dp

/** The smallest "20 of 20" on a card's art, where the count is wider than labelSmall's size lets it be. */
private val SHELF_COUNT_SMALLEST = 7.dp

/**
 * For you's card hidden until the next day ([SuggestionSettings.forYouHiddenUntil]: the next midnight in [now]'s
 * zone): its Hide, and its Play, which plays the mix the card stood for.
 */
internal fun SuggestionSettings.hiddenTillTomorrow(now: ZonedDateTime): SuggestionSettings =
    copy(forYouHiddenUntil = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli())

/** The Weekly mix's card hidden until the next mix ([SuggestionSettings.weeklyHiddenUntil]: midnight of [next] in [zone]): its Hide, and its Play. */
internal fun SuggestionSettings.hiddenTillNextMix(next: LocalDate, zone: ZoneId): SuggestionSettings =
    copy(weeklyHiddenUntil = next.atStartOfDay(zone).toInstant().toEpochMilli())

/**
 * For you on the Insights page, one item of its list right under your time (agreed with lane in1, which calls it), as
 * the Insights mockup draws it: on suggestions' teal ground, four of its covers, the compass mark, how many songs and
 * where they come from, and a teal Play; a tap on the row opens For you. Nothing while there is no mix; the Library
 * card's on/off and Hide are the card's only, so For you stays findable here. [page]: the page it is on, on [tab]; null
 * on the bar's Insights. [fromForYou]: Insights came back from For you's page, true until the row's first look.
 */
@Composable
fun ForYouInsights(tab: DockTab, modifier: Modifier = Modifier, page: Page? = null, fromForYou: Kept<Boolean>? = null) {
    val nav = LocalNavigator.current
    val ui = rememberLibraryUi() ?: return
    val playback = rememberPlayback()
    val picks = rememberForYou(ui.library, ui.settings.suggestions, tab, page, fromForYou) ?: return
    if (picks.isEmpty()) return
    val refs = picks.map { it.song.ref }
    val source = forYouSource(picks.at)
    val brand = LocalBrandColors.current
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .padding(start = ScreenPadding, end = ScreenPadding, top = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(brand.suggestionContainer)
            .clickable(onClickLabel = stringResource(R.string.lib_view_all)) { nav.open(Page.ForYou) }
            .padding(start = 12.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
    ) {
        MosaicTile(refs, size = 56.dp)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
            SuggestedMark(stringResource(R.string.suggest_for_you))
            Text(pluralStringResource(R.plurals.insights_for_you_songs, picks.size, picks.size), style = display(17, 22, weight = 650), color = colors.onSurface)
            Text(stringResource(R.string.insights_for_you_line), style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp), color = colors.onSurface)
        }
        RoundButton(R.drawable.ic_play_arrow_fill, stringResource(R.string.insights_play_song, stringResource(R.string.suggest_for_you)), container = brand.suggestion, tint = brand.suggestionContainer) {
            playback.play(refs, 0, source)
        }
    }
}

/** For you, More like this, the Weekly mix or On Repeat, on [tab]. */
@Composable
fun SuggestionPage(page: Page.SuggestionPages, tab: DockTab) {
    val ui = rememberLibraryUi() ?: return
    val library = ui.library ?: return MissingPage(ui)
    when (page) {
        Page.ForYou -> ForYouPage(ui, library, tab)
        is Page.MoreLike -> MoreLikePage(ui, library, page)
        Page.WeeklyMix -> WeeklyMixPage(ui, library, tab)
        Page.OnRepeat -> OnRepeatPage(ui, library)
    }
}

/** The line under each of [picks] that has a fact or a reason, by its song's path; none with Show reasons off. */
private fun reasonsOf(context: Context, picks: List<Pick>, ui: LibraryUi): Map<String, String> =
    if (!ui.settings.suggestions.showReasons) emptyMap() else picks.mapNotNull { pick -> (pick.fact?.let { factWords(context, it, ui) } ?: pick.reason?.let { reasonWords(context, it, ui) })?.let { pick.song.path to it } }.toMap()

/** Where the song sheet opens for the pick at [at]: with its reason and its fact, also with Show reasons off, and whether its list [leavesOutHeard]. */
private fun placeOf(context: Context, picks: List<Pick>, at: Int, ui: LibraryUi, leavesOutHeard: Boolean): SheetPlace =
    SheetPlace.Suggestion(picks.getOrNull(at)?.reason?.kept()?.toString(), leavesOutHeard, picks.getOrNull(at)?.fact?.let { factWords(context, it, ui) })

/**
 * The For you page: its list's date, its size and length, Play, Shuffle and Add all, then its songs each with its reason; ⋯
 * on a song has Not now, Never suggest this, More like this and Why this?. The page's ⋯ hides or shows the Library card.
 */
@Composable
private fun ForYouPage(ui: LibraryUi, library: Library, tab: DockTab) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val store = rememberSettingsStore()
    val scope = rememberCoroutineScope()
    val listed = rememberForYou(library, ui.settings.suggestions, tab, Page.ForYou)
    val picks = listed.orEmpty()
    val songs = picks.map { it.song }
    val reasons = reasonsOf(context, picks, ui)
    var menu by rememberSaveable { mutableStateOf(false) }
    val card = ui.settings.suggestions.forYouCard
    val title = stringResource(R.string.suggest_for_you)
    // Picks in their own order: a long list of them has the handle.
    SongListFrame(ui, songs, forYouSource(listed?.at), loaded = listed != null, index = rememberSongIndex(songs, null, ui.settings.library), topBar = { under, backdrop ->
        BackTopBar(title, under, backdrop, actions = {
            Box {
                ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.suggest_for_you_more), { menu = true })
                LyrifyMenu(expanded = menu, onDismiss = { menu = false }) {
                    MenuRow(stringResource(if (card) R.string.suggest_card_hide else R.string.suggest_card_show), R.drawable.ic_explore, {
                        menu = false
                        scope.launch { store.update { it.copy(suggestions = it.suggestions.copy(forYouCard = !card, forYouHiddenUntil = null)) } }
                    })
                }
            }
        }) { nav.back() }
    }) { list ->
        item(key = "meta", contentType = "meta") {
            val minutes = TimeUnit.MILLISECONDS.toMinutes(songs.sumOf { it.durationMs.coerceAtLeast(0) }).toInt()
            Text(
                listOf(
                    DateUtils.formatDateTime(context, (listed?.day ?: LocalDate.now()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY),
                    pluralStringResource(R.plurals.lib_songs, songs.size, songs.size),
                    pluralStringResource(R.plurals.lib_minutes, minutes, minutes),
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = ScreenPadding + 4.dp, vertical = 4.dp),
            )
        }
        item(key = "header", contentType = "header") { ListHeader(songs.size, pluralStringResource(R.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, onAddAll = list::addAll) }
        if (listed != null && songs.isEmpty()) {
            item(key = "empty", contentType = "empty") { EmptyState(EmptyArt.Icon(R.drawable.ic_explore), title, text = stringResource(if (library.songs.isEmpty()) R.string.suggest_for_you_empty else R.string.suggest_for_you_none)) }
        }
        songRows(list, place = { placeOf(context, picks, it, ui, leavesOutHeard = true) }, reason = { reasons[it.path] })
    }
}

// The Weekly mix and On Repeat (KJB 4.2)

/**
 * The Weekly mix's page (the mockup's): the day it was made, its size and length, Play, Shuffle and Add all, how it is
 * made (or, after a quiet week, that it leans on songs loved before), then its songs each with its reason; ⋯ on a song
 * has Not now, Never suggest this, More like this and Why this?. Before the first mix: when it comes and the plays so
 * far. The page's ⋯ opens Settings > Suggestions, where its day is.
 */
@Composable
private fun WeeklyMixPage(ui: LibraryUi, library: Library, tab: DockTab) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val looked by remember(nav, tab) { derivedStateOf { nav.state.shows(tab, Page.WeeklyMix) } }
    val weekly = rememberWeekly(library, ui.settings.suggestions, looked = looked, page = true)
    val picks = (weekly as? WeeklyMix.Made)?.picks.orEmpty()
    val songs = picks.map { it.song }
    val reasons = reasonsOf(context, picks, ui)
    var menu by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.suggest_weekly)
    SongListFrame(ui, songs, weeklySource(), loaded = weekly != null, index = rememberSongIndex(songs, null, ui.settings.library), topBar = { under, backdrop ->
        BackTopBar(title, under, backdrop, actions = {
            Box {
                ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.suggest_weekly_more), { menu = true })
                LyrifyMenu(expanded = menu, onDismiss = { menu = false }) {
                    MenuRow(stringResource(R.string.suggest_weekly_change_day), R.drawable.ic_calendar_month, {
                        menu = false
                        nav.open(Page.Settings(SettingsSection.SUGGESTIONS))
                    })
                }
            }
        }) { nav.back() }
    }) { list ->
        when (weekly) {
            is WeeklyMix.Made -> {
                item(key = "meta", contentType = "meta") {
                    val minutes = TimeUnit.MILLISECONDS.toMinutes(songs.sumOf { it.durationMs.coerceAtLeast(0) }).toInt()
                    Text(
                        listOf(
                            DateUtils.formatDateTime(context, weekly.made.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY),
                            pluralStringResource(R.plurals.lib_songs, songs.size, songs.size),
                            pluralStringResource(R.plurals.lib_minutes, minutes, minutes),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = ScreenPadding + 4.dp, vertical = 4.dp),
                    )
                }
                item(key = "header", contentType = "header") { ListHeader(songs.size, pluralStringResource(R.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, onAddAll = list::addAll) }
                item(key = "note", contentType = "note") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 4.dp, bottom = 8.dp)) {
                        Icon(painterResource(R.drawable.ic_explore), contentDescription = null, tint = LocalBrandColors.current.suggestion, modifier = Modifier.padding(top = 1.dp).size(18.dp))
                        Text(
                            if (weekly.quiet) stringResource(R.string.suggest_weekly_quiet_note) else stringResource(R.string.suggest_weekly_note, weekdayText(weekly.made)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                songRows(list, place = { placeOf(context, picks, it, ui, leavesOutHeard = !weekly.quiet) }, reason = { reasons[it.path] })
            }
            is WeeklyMix.Waiting -> item(key = "empty", contentType = "empty") {
                EmptyState(
                    EmptyArt.Icon(R.drawable.ic_calendar_month),
                    stringResource(R.string.suggest_weekly_first_title, weekdayText(weekly.next)),
                    text = pluralStringResource(R.plurals.suggest_weekly_first_text, WEEKLY_FIRST_PLAYS, WEEKLY_FIRST_PLAYS, weekly.plays),
                )
            }
            null -> Unit
        }
    }
}

/**
 * On Repeat's page (the mockup's): the last 30 days, its size and length, Play, Shuffle and Add all, what it holds, then
 * its songs, the most played first, each with how often it was played. Until it has 5 songs it counts up; with nothing
 * played in those days it says so and opens Most played.
 */
@Composable
private fun OnRepeatPage(ui: LibraryUi, library: Library) {
    val nav = LocalNavigator.current
    val repeat = rememberOnRepeat(library)
    val counted = repeat?.takeIf { it.ready }?.songs.orEmpty().mapNotNull { played -> library.song(played.song.path)?.let { it to played.count } }
    val songs = counted.map { it.first }
    val plays = counted.associate { (song, count) -> song.path to count }
    val title = stringResource(R.string.suggest_on_repeat)
    SongListFrame(ui, songs, onRepeatSource(), loaded = repeat != null, index = rememberSongIndex(songs, null, ui.settings.library), topBar = { under, backdrop -> BackTopBar(title, under, backdrop) { nav.back() } }) { list ->
        when {
            repeat == null -> Unit
            repeat.ready -> {
                item(key = "meta", contentType = "meta") {
                    val minutes = TimeUnit.MILLISECONDS.toMinutes(songs.sumOf { it.durationMs.coerceAtLeast(0) }).toInt()
                    Text(
                        listOf(
                            stringResource(R.string.suggest_last_30_days),
                            pluralStringResource(R.plurals.lib_songs, songs.size, songs.size),
                            pluralStringResource(R.plurals.lib_minutes, minutes, minutes),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = ScreenPadding + 4.dp, vertical = 4.dp),
                    )
                }
                item(key = "header", contentType = "header") { ListHeader(songs.size, pluralStringResource(R.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, onAddAll = list::addAll) }
                item(key = "note", contentType = "note") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 4.dp, bottom = 8.dp)) {
                        Icon(painterResource(R.drawable.ic_repeat), contentDescription = null, tint = LocalBrandColors.current.suggestion, modifier = Modifier.padding(top = 1.dp).size(18.dp))
                        Text(stringResource(R.string.suggest_on_repeat_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                songRows(list, note = { song -> plays[song.path]?.let { playsNote(it) } })
            }
            repeat.played -> item(key = "empty", contentType = "empty") {
                EmptyState(
                    EmptyArt.Icon(R.drawable.ic_repeat),
                    stringResource(R.string.suggest_on_repeat_waiting_title),
                    text = pluralStringResource(R.plurals.suggest_on_repeat_waiting_text, ON_REPEAT_FROM, ON_REPEAT_FROM, repeat.songs.size),
                )
            }
            else -> item(key = "empty", contentType = "empty") {
                EmptyState(
                    EmptyArt.Icon(R.drawable.ic_repeat),
                    stringResource(R.string.suggest_on_repeat_none_title),
                    text = stringResource(R.string.suggest_on_repeat_none_text),
                    action = stringResource(R.string.suggest_open_most_played),
                    onAction = { nav.open(Page.BuiltIn(BuiltInList.MOST_PLAYED)) },
                )
            }
        }
    }
}

// More like this

/** What More like this starts from in [library], the [kind] of it at [key]; null when it is gone. */
private fun seedOf(kind: SeedKind, key: String, library: Library): Seed? = when (kind) {
    SeedKind.SONG -> library.resolver.find(SongRef(key))?.let(Seed::OfSong)
    SeedKind.ALBUM -> library.album(key)?.let(Seed::OfAlbum)
    SeedKind.ARTIST -> library.artist(key)?.let(Seed::OfArtist)
}

/**
 * More like this: the song, album or artist it starts from, what it is based on (a chip for each part found, each turning
 * that part on or off), Play, Shuffle and Add all, then the songs with their reasons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoreLikePage(ui: LibraryUi, library: Library, page: Page.MoreLike) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val suggestions = rememberSuggestions()
    val seed = remember(library, page) { seedOf(page.seed, page.key, library) } ?: return MissingPage(ui)
    // The parts turned off, by name, so a turn of the phone keeps them.
    var off by rememberSaveable { mutableStateOf("") }
    val bases = Basis.entries.filterNot { it.name in off.split(',') }.toSet()
    val found by produceState<MoreLike?>(null, seed, off) { value = suggestions.moreLike(seed, bases) }
    val picks = found?.picks.orEmpty()
    val songs = picks.map { it.song }
    val reasons = reasonsOf(context, picks, ui)
    val (name, line) = when (seed) {
        is Seed.OfSong -> ui.title(seed.song) to listOfNotNull(seed.song.artist, seed.song.album).joinToString(" · ")
        is Seed.OfAlbum -> seed.album.title to seed.album.artist.orEmpty()
        is Seed.OfArtist -> seed.artist.name to pluralStringResource(R.plurals.lib_songs, seed.artist.songs.size, seed.artist.songs.size)
    }
    val title = stringResource(R.string.suggest_like_title, name)
    val source = QueueSource(SourceKind.SUGGESTIONS, "$MORE_LIKE_KEY ${page.seed} ${bases.joinToString(",")} ${page.key}", title)
    SongListFrame(ui, songs, source, loaded = found != null, index = rememberSongIndex(songs, null, ui.settings.library), topBar = { under, backdrop -> BackTopBar(stringResource(R.string.suggest_more_like), under, backdrop) { nav.back() } }) { list ->
        item(key = "seed", contentType = "seed") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp)) {
                when (seed) {
                    is Seed.OfSong -> SongCover(SongArt(seed.song.path, seed.song.ref.mediaStoreId), size = 56.dp)
                    is Seed.OfAlbum -> seed.album.songs.firstOrNull()?.let { SongCover(SongArt(it.path, it.ref.mediaStoreId), size = 56.dp) }
                    is Seed.OfArtist -> ArtistAvatar(seed.artist, size = 56.dp)
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (seed is Seed.OfSong) SongLength(seed.song.durationMs)
                    }
                }
            }
        }
        val shown = found?.bases.orEmpty()
        if (shown.isNotEmpty()) {
            item(key = "based on", contentType = "based on") {
                Column(Modifier.padding(horizontal = ScreenPadding, vertical = 4.dp)) {
                    SectionTitle(stringResource(R.string.suggest_based_on))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                        shown.forEach { basis ->
                            val on = basis in bases
                            LyrifyChip(on, { off = (if (on) off.split(',') + basis.name else off.split(',') - basis.name).filter(String::isNotEmpty).joinToString(",") }, Role.Checkbox, icon = if (on) R.drawable.ic_check else null) {
                                Text(
                                    when (basis) {
                                        Basis.TOGETHER -> stringResource(R.string.suggest_basis_together)
                                        Basis.ARTIST -> stringResource(if (seed is Seed.OfArtist) R.string.suggest_basis_like_artist else R.string.suggest_basis_artist)
                                        Basis.GENRE -> found?.genre ?: stringResource(R.string.suggest_basis_genre)
                                        Basis.YEARS -> stringResource(R.string.suggest_basis_years)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        item(key = "header", contentType = "header") { ListHeader(songs.size, pluralStringResource(R.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, onAddAll = list::addAll) }
        if (found != null && songs.isEmpty()) {
            item(key = "empty", contentType = "empty") { EmptyState(EmptyArt.Icon(R.drawable.ic_explore), stringResource(R.string.suggest_more_like), text = stringResource(R.string.suggest_more_like_empty)) }
        }
        songRows(list, place = { placeOf(context, picks, it, ui, leavesOutHeard = false) }, reason = { reasons[it.path] })
    }
}

// Settings

/**
 * Settings > Suggestions, after Playback: Autoplay, where Smart shuffle is, How adventurous, Show reasons, the weekly
 * mix (on or off, its day and its notification, KJB 4.2), the sound analysis's progress with its Pause switch (KJB
 * 4.2), the never list and Suggestions health.
 */
@Composable
internal fun SuggestionsSection(sections: SettingsSections, onOpen: (Page) -> Unit) {
    SettingsSectionCard(SettingsSection.SUGGESTIONS, sections) { SuggestionSettingsRows(onOpen) }
}

@Composable
private fun SuggestionSettingsRows(onOpen: (Page) -> Unit) {
    val store = rememberSettingsStore()
    val scope = rememberCoroutineScope()
    val settings = rememberSettings().suggestions
    val change = { block: (SuggestionSettings) -> SuggestionSettings -> scope.launch { store.update { it.copy(suggestions = block(it.suggestions)) } } }
    val colors = MaterialTheme.colorScheme
    GroupedRows {
        SwitchRow(SettingItem.AUTOPLAY, stringResource(R.string.set_autoplay_detail), settings.autoplay, first = true) { on -> change { it.copy(autoplay = on) } }
        GroupedRow(SettingItem.SMART_SHUFFLE.icon, stringResource(SettingItem.SMART_SHUFFLE.title), colors.surfaceContainerHighest, colors.onSurfaceVariant, Modifier.foundMark(SettingItem.SMART_SHUFFLE), supporting = { Text(stringResource(R.string.set_smart_shuffle_detail)) })
        GroupedRow(SettingItem.ADVENTURE.icon, stringResource(SettingItem.ADVENTURE.title), colors.surfaceContainerHighest, colors.onSurfaceVariant, Modifier.foundMark(SettingItem.ADVENTURE), supporting = { Text(stringResource(R.string.set_adventure_detail)) })
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            AdventureChoice(settings.adventure)
            Text(mixWords(settings.adventure), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        SwitchRow(SettingItem.REASONS, stringResource(R.string.set_reasons_detail), settings.showReasons) { on -> change { it.copy(showReasons = on) } }
        val context = LocalContext.current
        // The weekly mix (KJB 4.2): on or off, its day, and its one notification, off unless turned on.
        SwitchRow(SettingItem.WEEKLY_MIX, stringResource(R.string.set_weekly_detail), settings.weeklyMix) { on -> change { it.copy(weeklyMix = on) } }
        if (settings.weeklyMix) {
            var days by remember { mutableStateOf(false) }
            val today = rememberToday().toJavaLocalDate()
            Box {
                ValueRow(SettingItem.WEEKLY_DAY, weekdayText(today.with(TemporalAdjusters.nextOrSame(settings.weeklyDay.toJavaDayOfWeek())))) { days = true }
                LyrifyMenu(expanded = days, onDismiss = { days = false }) {
                    DayOfWeek.entries.forEach { day ->
                        MenuRow(weekdayText(today.with(TemporalAdjusters.nextOrSame(day))), null, {
                            days = false
                            // A new day makes a new mix at once: a hide of the old one goes with it.
                            change { it.copy(weeklyDay = day.toKotlinDayOfWeek(), weeklyHiddenUntil = null) }
                        }, selected = day == settings.weeklyDay.toJavaDayOfWeek())
                    }
                }
            }
            val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
            SwitchRow(SettingItem.WEEKLY_NOTIFY, stringResource(R.string.set_weekly_notify_detail), settings.weeklyNotify) { on ->
                change { it.copy(weeklyNotify = on) }
                if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsAllowed(context)) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val sound by produceState<Pair<Int, Int>?>(null) { value = SoundAnalysis.progress(context) }
        val number = remember { NumberFormat.getIntegerInstance() }
        SwitchRow(
            SettingItem.SOUND_PAUSE,
            sound?.let { (done, all) -> pluralStringResource(R.plurals.set_sound_progress, all, number.format(done), number.format(all)) } ?: stringResource(R.string.set_sound_counting),
            settings.soundPaused,
        ) { on -> change { it.copy(soundPaused = on) } }
        val now = System.currentTimeMillis()
        val snoozed = settings.notNow.count { it.at > now }
        val never = settings.never.size
        val value = if (never + snoozed == 0) {
            stringResource(R.string.set_hidden_none)
        } else {
            listOfNotNull(
                pluralStringResource(R.plurals.set_never_value, never, never),
                snoozed.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.set_not_now_value, it, it) },
            ).joinToString(" · ")
        }
        ValueRow(SettingItem.NEVER, value) { onOpen(Page.NeverSuggest) }
        ValueRow(SettingItem.HEALTH, stringResource(R.string.health_sentence)) { onOpen(Page.SuggestionsHealth) }
    }
}

/**
 * Songs you said never to suggest, the latest first, each with Allow again; then the songs on Not now, the soonest back
 * first, each with the day it comes back and Allow now. Songs no longer on the phone are left out.
 */
@Composable
fun NeverSuggestPage() {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val ui = rememberLibraryUi() ?: return
    val suggestions = rememberSuggestions()
    val scope = rememberCoroutineScope()
    val library = ui.library
    val settings = ui.settings.suggestions
    val now = remember { System.currentTimeMillis() }
    val never = settings.never.sortedByDescending { it.at }.mapNotNull { held -> library?.resolver?.find(held.song)?.let { held to it } }
    val snoozed = settings.notNow.filter { it.at > now }.sortedBy { it.at }.mapNotNull { held -> library?.resolver?.find(held.song)?.let { held to it } }
    PageFrame(topBar = { under, backdrop -> BackTopBar(stringResource(R.string.never_title), under, backdrop) { nav.back() } }) { padding ->
        val reduced = LocalReducedMotion.current
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            item(key = "sentence", contentType = "sentence") {
                Text(stringResource(R.string.never_sentence), style = MaterialTheme.typography.bodyMedium, color = muted, modifier = rowMotion(reduced).padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 4.dp, bottom = 12.dp))
            }
            if (library != null && never.isEmpty() && snoozed.isEmpty()) {
                item(key = "empty", contentType = "empty") { EmptyState(EmptyArt.Icon(R.drawable.ic_block), stringResource(R.string.never_empty_title), rowMotion(reduced), text = stringResource(R.string.never_empty)) }
            }
            items(never.size, key = { "never ${never[it].first.song.path}" }, contentType = { "row" }) { at ->
                val (held, song) = never[at]
                val title = ui.title(song)
                HiddenRow(song, title, rowMotion(reduced), line = stringResource(R.string.never_since, dayWords(context, held.at)), action = stringResource(R.string.never_allow), words = stringResource(R.string.never_allow_song, title)) {
                    scope.launch { suggestions.allow(held.song) }
                }
            }
            if (snoozed.isNotEmpty()) {
                item(key = "not now", contentType = "heading") {
                    Column(rowMotion(reduced).padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 16.dp)) {
                        SectionTitle(stringResource(R.string.suggest_not_now))
                        Text(stringResource(R.string.never_not_now_sentence), style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
                    }
                }
            }
            items(snoozed.size, key = { "not now ${snoozed[it].first.song.path}" }, contentType = { "row" }) { at ->
                val (held, song) = snoozed[at]
                val title = ui.title(song)
                HiddenRow(song, title, rowMotion(reduced), line = stringResource(R.string.never_back_on, dayWords(context, held.at)), action = stringResource(R.string.never_allow_now), words = stringResource(R.string.never_allow_now_song, title)) {
                    scope.launch { suggestions.allow(held.song) }
                }
            }
        }
    }
}

/**
 * Suggestions health (plan Q2.5): three plain numbers over the last 30 days, worked out on the phone. How often a simple
 * guess had the next song, beside a simpler one, suggested songs skipped beside plain Shuffle's, and discoveries kept;
 * when they were last worked out, and Check again.
 */
@Composable
fun SuggestionsHealthPage() {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val suggestions = rememberSuggestions()
    var asked by remember { mutableIntStateOf(0) }
    val checked by produceState<HealthNow?>(null, asked) {
        value = null
        value = suggestions.health(again = asked > 0)
    }
    val percent = remember { NumberFormat.getPercentInstance() }
    PageFrame(topBar = { under, backdrop -> BackTopBar(stringResource(R.string.set_health), under, backdrop) { nav.back() } }) { padding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            item(key = "sentence", contentType = "sentence") {
                Text(
                    stringResource(R.string.health_sentence),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = rowMotion(reduced).padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 4.dp, bottom = 12.dp),
                )
            }
            val (health, at) = checked ?: return@LazyColumn
            item(key = "guessed", contentType = "metric") {
                val enough = health.steps > 0
                HealthCard(
                    stringResource(R.string.health_guessed),
                    if (enough) percent.format(health.hitRate) else stringResource(R.string.health_not_yet),
                    if (enough) stringResource(R.string.health_guessing, percent.format(health.baseline)) else null,
                    stringResource(R.string.health_guessed_line),
                    if (enough) stringResource(if (health.hitRate > health.baseline) R.string.health_guessed_better else R.string.health_guessed_not_yet) else null,
                    rowMotion(reduced),
                )
            }
            item(key = "skipped", contentType = "metric") {
                val enough = health.suggestedPlays > 0
                val mine = if (enough) health.suggestedSkips.toDouble() / health.suggestedPlays else 0.0
                val shuffle = if (health.shufflePlays > 0) health.shuffleSkips.toDouble() / health.shufflePlays else null
                HealthCard(
                    stringResource(R.string.health_skipped),
                    if (enough) percent.format(mine) else stringResource(R.string.health_not_yet),
                    shuffle?.let { stringResource(R.string.health_shuffle_skipped, percent.format(it)) },
                    null,
                    if (enough && shuffle != null) stringResource(if (mine < shuffle) R.string.health_skipped_fewer else R.string.health_skipped_more) else null,
                    rowMotion(reduced),
                )
            }
            item(key = "kept", contentType = "metric") {
                HealthCard(stringResource(R.string.health_kept), stringResource(R.string.health_kept_value, health.kept, health.discoveries), null, stringResource(R.string.health_kept_line), null, rowMotion(reduced))
            }
            item(key = "checked", contentType = "foot") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = rowMotion(reduced).padding(horizontal = ScreenPadding + 4.dp, vertical = 12.dp)) {
                    Text(
                        stringResource(R.string.health_checked, DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    LyrifyButton(stringResource(R.string.health_check_again), { asked++ }, kind = ButtonKind.SECONDARY, compact = true)
                }
            }
        }
    }
}

/** One of Suggestions health's numbers: its [name], [value] and what it is beside ([compare]), a [line] and its [verdict]. */
@Composable
private fun HealthCard(name: String, value: String, compare: String?, line: String?, verdict: String?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.padding(horizontal = ScreenPadding, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(colors.surfaceContainerLow).padding(16.dp),
    ) {
        Text(name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        compare?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
        line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        verdict?.let {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = LocalBrandColors.current.highlight, modifier = Modifier.size(18.dp))
                Text(it, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
