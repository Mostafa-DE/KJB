package app.lyrify.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.lyrify.BuildConfig
import app.lyrify.R
import app.lyrify.huddle.CampPhase
import app.lyrify.settings.Settings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// What's new (KJB 4.2, lane fx9; the owner's mockup whats-new-v1): once after an update, a sheet of cards about what
// came in the releases since the one last seen, newest first, each with Try it where there is a place to try it. Settings
// > About opens it again with every release's cards. A release adds its entry to [RELEASES]; nothing else changes.

/**
 * Where a card's Try it goes: the Huddle page (a Camp starts there), there at your photo and name ([PHOTO], av1), the
 * player or its lyrics ([needsSong]), or For you.
 */
enum class TryIt(val needsSong: Boolean) { HUDDLE(false), PHOTO(false), PLAYER(true), LYRICS(true), FOR_YOU(false) }

/**
 * A card: its [title] and [text], its [art] (the panel's gradient, the same in both themes, as Huddle's grounds are) with
 * the [icon] on it in [BrandLilac], and where Try it goes ([tryIt]; none: no Try it).
 */
@Immutable
data class WhatsNewCard(@StringRes val title: Int, @StringRes val text: Int, @DrawableRes val icon: Int, val art: List<Color>, val tryIt: TryIt? = null)

/** A release's [cards], by its [versionCode]; its [name] is the eyebrow's ("New in KJB 4.2"). */
@Immutable
data class Release(val versionCode: Int, val name: String, val cards: List<WhatsNewCard>)

/**
 * Every release's cards, the newest first. KJB 4.6 is versionCode 26, KJB 4.5 is 25, KJB 4.4.2 is 24, KJB 4.4.1 is 23, KJB 4.4 is 22, KJB 4.3 is 21 (a 4.3 test build
 * was 20), KJB 4.2 is 19 (4.1.0 is 18). Each card's art takes the app's own deep accents (Theme.kt), the mockup's hues. 4.2: Camp's coral glow to the
 * ticket's purple, a friend's blue to the ink violet, the story's teal sea, a friend's amber to coral, and a friend's
 * violet to the ink violet. 4.3: the coral glow to the ticket's pink, a friend's blue to the ticket's purple, a friend's
 * pink to amber, the story's teal to the ink violet, a friend's green to the story's deep sea, the medal's violet to
 * the ink violet, a friend's teal to the ticket's pink (av1), and a friend's coral to the ticket's purple (cj1). 4.4: the
 * same eight grounds, the medal's violet first. 4.4.1: the coral glow to the ticket's pink, and a friend's teal to the
 * ticket's pink. 4.4.2: the story's teal sea, the coral glow to the ticket's pink, a friend's blue to the ticket's
 * purple, and the medal's violet. 4.5: a friend's pink to amber, the coral glow to the ticket's pink, a friend's blue to
 * the ticket's purple, the story's teal to the ink violet, a friend's coral to the ticket's purple, and the medal's
 * violet to the ink violet. 4.6: a friend's pink to amber, the coral glow to the ticket's pink, a friend's blue to the
 * ticket's purple, a friend's coral to the ticket's purple, and the story's teal sea.
 */
val RELEASES: List<Release> = listOf(
    Release(
        26,
        "4.6",
        listOf(
            WhatsNewCard(R.string.whats_new_added_by_title, R.string.whats_new_added_by_text, R.drawable.ic_person, listOf(FriendColors[4], FriendColors[3]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_stage_title, R.string.whats_new_stage_text, R.drawable.ic_send, listOf(HuddleEmptyGlows[0], HuddleTicket[2])),
            WhatsNewCard(R.string.whats_new_crew_title, R.string.whats_new_crew_text, R.drawable.ic_group, listOf(FriendColors[5], HuddleTicket[1]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_pit_title, R.string.whats_new_pit_text, R.drawable.ic_huddle, listOf(FriendColors[0], HuddleTicket[0])),
            WhatsNewCard(R.string.whats_new_one_row_title, R.string.whats_new_one_row_text, R.drawable.ic_music_note, listOf(StoryTeal[0], StoryTeal[2]), TryIt.PLAYER),
        ),
    ),
    Release(
        25,
        "4.5",
        listOf(
            WhatsNewCard(R.string.whats_new_shout_title, R.string.whats_new_shout_text, R.drawable.ic_add_reaction, listOf(FriendColors[4], FriendColors[3]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_dedicate_title, R.string.whats_new_dedicate_text, R.drawable.ic_mail, listOf(HuddleEmptyGlows[0], HuddleTicket[2]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_suggest_title, R.string.whats_new_suggest_text, R.drawable.ic_playlist_add, listOf(FriendColors[5], HuddleTicket[1]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_exit_title, R.string.whats_new_exit_text, R.drawable.ic_logout, listOf(StoryTeal[0], OwnFaceColor), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_recap_title, R.string.whats_new_recap_text, R.drawable.ic_emoji_events, listOf(FriendColors[0], HuddleTicket[0])),
            WhatsNewCard(R.string.whats_new_social_title, R.string.whats_new_social_text, R.drawable.ic_system_update, listOf(MedalViolet[1], OwnFaceColor)),
        ),
    ),
    Release(
        24,
        "4.4.2",
        listOf(
            WhatsNewCard(R.string.whats_new_speed_title, R.string.whats_new_speed_text, R.drawable.ic_speed, listOf(StoryTeal[0], StoryTeal[2]), TryIt.PLAYER),
            WhatsNewCard(R.string.whats_new_listeners_title, R.string.whats_new_listeners_text, R.drawable.ic_headphones, listOf(HuddleEmptyGlows[0], HuddleTicket[2]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_camp_queue_title, R.string.whats_new_camp_queue_text, R.drawable.ic_queue_music, listOf(FriendColors[5], HuddleTicket[1]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_fixes_title, R.string.whats_new_fixes_text, R.drawable.ic_tune, listOf(MedalViolet[1], OwnFaceColor)),
        ),
    ),
    Release(
        23,
        "4.4.1",
        listOf(
            WhatsNewCard(R.string.whats_new_smooth_title, R.string.whats_new_smooth_text, R.drawable.ic_headphones, listOf(HuddleEmptyGlows[0], HuddleTicket[2]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_sorted_title, R.string.whats_new_sorted_text, R.drawable.ic_send, listOf(FriendColors[1], HuddleTicket[2]), TryIt.HUDDLE),
        ),
    ),
    Release(
        22,
        "4.4",
        listOf(
            WhatsNewCard(R.string.whats_new_together_title, R.string.whats_new_together_text, R.drawable.ic_system_update, listOf(MedalViolet[1], OwnFaceColor)),
            WhatsNewCard(R.string.whats_new_start_title, R.string.whats_new_start_text, R.drawable.ic_schedule, listOf(HuddleEmptyGlows[0], HuddleTicket[2]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_pause_title, R.string.whats_new_pause_text, R.drawable.ic_pause_circle, listOf(FriendColors[5], HuddleTicket[1]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_queue_title, R.string.whats_new_queue_text, R.drawable.ic_queue_music, listOf(StoryTeal[0], OwnFaceColor), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_react18_title, R.string.whats_new_react18_text, R.drawable.ic_add_reaction, listOf(FriendColors[4], FriendColors[3]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_steady_title, R.string.whats_new_steady_text, R.drawable.ic_headphones, listOf(FriendColors[6], StoryTeal[2])),
            WhatsNewCard(R.string.whats_new_share_title, R.string.whats_new_share_text, R.drawable.ic_share, listOf(FriendColors[1], HuddleTicket[2]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_camps_title, R.string.whats_new_camps_text, R.drawable.ic_bar_chart, listOf(FriendColors[0], HuddleTicket[0])),
        ),
    ),
    Release(
        21,
        "4.3",
        listOf(
            WhatsNewCard(R.string.whats_new_join_title, R.string.whats_new_join_text, R.drawable.ic_group, listOf(HuddleEmptyGlows[0], HuddleTicket[2]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_control_title, R.string.whats_new_control_text, R.drawable.ic_touch_app, listOf(FriendColors[5], HuddleTicket[1]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_react_title, R.string.whats_new_react_text, R.drawable.ic_add_reaction, listOf(FriendColors[4], FriendColors[3]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_getting_title, R.string.whats_new_getting_text, R.drawable.ic_headphones, listOf(StoryTeal[0], OwnFaceColor), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_widget_title, R.string.whats_new_widget_text, R.drawable.ic_widgets, listOf(FriendColors[6], StoryTeal[2])),
            WhatsNewCard(R.string.whats_new_update_title, R.string.whats_new_update_text, R.drawable.ic_system_update, listOf(MedalViolet[1], OwnFaceColor)),
            WhatsNewCard(R.string.whats_new_photo_title, R.string.whats_new_photo_text, R.drawable.ic_photo_library, listOf(FriendColors[1], HuddleTicket[2]), TryIt.PHOTO),
            WhatsNewCard(R.string.whats_new_face_title, R.string.whats_new_face_text, R.drawable.ic_person, listOf(FriendColors[0], HuddleTicket[0]), TryIt.HUDDLE),
        ),
    ),
    Release(
        19,
        "4.2",
        listOf(
            WhatsNewCard(R.string.whats_new_camp_title, R.string.whats_new_camp_text, R.drawable.ic_local_fire_department, listOf(HuddleEmptyGlows[0], HuddleTicket[1]), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_send_title, R.string.whats_new_send_text, R.drawable.ic_send, listOf(FriendColors[5], OwnFaceColor), TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_mood_title, R.string.whats_new_mood_text, R.drawable.ic_graphic_eq, listOf(StoryTeal[0], StoryTeal[2]), TryIt.PLAYER),
            WhatsNewCard(R.string.whats_new_built_title, R.string.whats_new_built_text, R.drawable.ic_explore, listOf(FriendColors[3], FriendColors[0]), TryIt.FOR_YOU),
            WhatsNewCard(R.string.whats_new_lyrics_title, R.string.whats_new_lyrics_text, R.drawable.ic_lyrics, listOf(FriendColors[2], OwnFaceColor), TryIt.LYRICS),
        ),
    ),
)

// The rules, pure so they are tested on the JVM

/**
 * What a phone stores as seen at KJB's first start of this version ([current]): a new install, nothing [seen] stored,
 * its setup not finished ([setupDone]) and showing ([setupShows]: a new install has no All files access), has seen this
 * version's cards, so it is shown none. Null for every other phone: one updated from 3.0 to 4.1 finished setup there,
 * and one from 2.0 skips it with both grants (settings.json is kept by an update and never comes back from Android's
 * backup), so its cards show.
 */
fun whatsNewFirstSeen(seen: Int, setupDone: Boolean, setupShows: Boolean, current: Int): Int? = current.takeIf { seen == 0 && !setupDone && setupShows }

/** The [releases] whose cards show after the one last [seen], up to this version ([current]), the newest first. */
fun whatsNewDue(seen: Int, current: Int, releases: List<Release> = RELEASES): List<Release> =
    releases.filter { it.versionCode in seen + 1..current }.sortedByDescending { it.versionCode }

/**
 * Whether What's new opens now: it is [due] and KJB is calm: not in a Camp ([camp]: joining, listening, stepped out or
 * hosting), no tour showing or still to come ([touring]), and its window has the focus ([focused]; a sheet, a dialog or
 * Android's own question over KJB takes it).
 */
fun whatsNewOpens(due: Boolean, camp: CampPhase, touring: Boolean, focused: Boolean): Boolean =
    due && camp !in setOf(CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT, CampPhase.HOSTING) && !touring && focused

// In the composition

/**
 * What's new by itself (the shell places it): once releases since the one last [seen] are due ([whatsNewDue], up to
 * [current]) and KJB has been calm for [CALM_MS] ([whatsNewOpens]; [camp]: the Camp's phase; a tour not [tourSeen] yet
 * comes first, once the library is read), it opens and is stored as seen at once ([onSettings]), however it is closed.
 * Not calm, it waits for the next calm moment, or the next start.
 */
@Composable
fun WhatsNewHost(seen: Int, tourSeen: Boolean, camp: CampPhase, onSettings: ((Settings) -> Settings) -> Unit, current: Int = BuildConfig.VERSION_CODE) {
    // The version seen before the sheet opened, while it shows: kept across a turn of the phone, as settings say seen.
    var after by rememberSaveable { mutableStateOf<Int?>(null) }
    val tour = LocalTour.current
    val opens = after == null && whatsNewOpens(whatsNewDue(seen, current).isNotEmpty(), camp, tour != null && (tour.state != null || !tourSeen && !tour.ended), LocalWindowInfo.current.isWindowFocused)
    LaunchedEffect(opens) {
        if (!opens) return@LaunchedEffect
        delay(CALM_MS)
        after = seen
        onSettings { it.copy(nav = it.nav.copy(whatsNewSeen = current)) }
    }
    after?.let { from -> WhatsNewSheet(whatsNewDue(from, current)) { after = null } }
}

/**
 * The cards of [releases] in one sheet (the mockup's): "New in KJB 4.2" (the card's own release) and Skip, the cards
 * turned by a swipe or Next, each an art panel, a title and its lines, a dot for each card ("Card 2 of 5" for TalkBack
 * as they turn), then Try it where the card has a place to try it now ([TryIt.needsSong]: a song in KJB's player), and
 * Next, or Done on the last. Skip, Done, Back, a tap outside or a drag down close it ([onDismiss]); Try it closes it and
 * goes there, Back coming back to where it was.
 */
@Composable
fun WhatsNewSheet(releases: List<Release>, onDismiss: () -> Unit) {
    val cards = releases.flatMap { release -> release.cards.map { release to it } }
    val pager = rememberPagerState { cards.size }
    val scope = rememberCoroutineScope()
    val nav = LocalNavigator.current
    val colors = MaterialTheme.colorScheme
    val (release, card) = cards[pager.currentPage]
    val tryIt = card.tryIt?.takeIf { !it.needsSong || LocalPlayingPath.current != null }
    val last = pager.currentPage == cards.lastIndex
    val skip = stringResource(R.string.whats_new_skip)
    val count = stringResource(R.string.whats_new_card_count, pager.currentPage + 1, cards.size)
    LyrifySheet(
        onDismiss = onDismiss,
        padding = 0.dp,
        room = false,
        footer = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                if (tryIt != null) {
                    LyrifyButton(
                        stringResource(R.string.whats_new_try),
                        onClick = {
                            onDismiss()
                            when (tryIt) {
                                TryIt.HUDDLE -> nav.open(Page.Huddle(), keepOrigin = true)
                                TryIt.PHOTO -> nav.open(Page.Huddle(profile = true), keepOrigin = true)
                                TryIt.PLAYER -> nav.show(FullScreen.Player)
                                TryIt.LYRICS -> nav.show(FullScreen.FullLyrics)
                                TryIt.FOR_YOU -> nav.open(Page.ForYou, keepOrigin = true)
                            }
                        },
                        modifier = Modifier.weight(1f),
                        kind = ButtonKind.SECONDARY,
                    )
                }
                LyrifyButton(
                    stringResource(if (last) R.string.tour_done else R.string.tour_next),
                    onClick = { if (last) onDismiss() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 20.dp, end = 8.dp)) {
            Text(stringResource(R.string.whats_new_eyebrow, release.name).uppercase(), style = CardKicker, color = colors.primary, modifier = Modifier.weight(1f))
            LyrifyButton(
                stringResource(R.string.tour_skip),
                onClick = onDismiss,
                modifier = Modifier.semantics { contentDescription = skip },
                kind = ButtonKind.GHOST,
                compact = true,
                contentColor = colors.onSurfaceVariant,
            )
        }
        // Every card measured, so the sheet keeps the tallest one's height as they turn; TalkBack reaches the one shown only.
        HorizontalPager(pager, contentPadding = PaddingValues(horizontal = 20.dp), pageSpacing = 20.dp, beyondViewportPageCount = cards.size, verticalAlignment = Alignment.Top) { page ->
            val shown = cards[page].second
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = if (page == pager.currentPage) Modifier else Modifier.clearAndSetSemantics {}) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(168.dp)
                        .background(Brush.linearGradient(shown.art), RoundedCornerShape(24.dp)),
                ) {
                    Icon(painterResource(shown.icon), contentDescription = null, tint = BrandLilac, modifier = Modifier.size(64.dp))
                }
                Text(stringResource(shown.title), style = display(22, 28, tracking = -0.01, weight = 650), modifier = Modifier.padding(top = 12.dp).semantics { heading() })
                Text(stringResource(shown.text), style = body(15f, 22), color = colors.onSurfaceVariant)
            }
        }
        StepDots(
            pager.currentPage + 1,
            cards.size,
            Modifier.align(Alignment.CenterHorizontally).clearAndSetSemantics {
                contentDescription = count
                liveRegion = LiveRegionMode.Polite
            },
        )
    }
}

/** How long KJB stays calm before What's new opens by itself: a sheet or dialog about to show comes first. */
const val CALM_MS: Long = 1_000
