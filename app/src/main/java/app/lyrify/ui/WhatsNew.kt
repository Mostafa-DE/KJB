package app.lyrify.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import app.lyrify.BuildConfig
import app.lyrify.R
import app.lyrify.huddle.CampPhase
import app.lyrify.settings.Settings

// What's new (KJB 4.2, lane fx9; the owner's mockup whats-new-v1): once after an update, a sheet of cards about what
// came in the releases since the one last seen, newest first, each with Try it where there is a place to try it. Settings
// > About opens it again with every release's cards. A release adds its entry to [RELEASES]; nothing else changes.

/** Where a card's Try it goes: the Huddle page (a Camp starts there), the player or its lyrics ([needsSong]), or For you. */
enum class TryIt(val needsSong: Boolean) { HUDDLE(false), PLAYER(true), LYRICS(true), FOR_YOU(false) }

/** A card: its [title] and [text], the [icon] on its art, and where Try it goes ([tryIt]; none: no Try it). */
@Immutable
data class WhatsNewCard(@StringRes val title: Int, @StringRes val text: Int, @DrawableRes val icon: Int, val tryIt: TryIt? = null)

/** A release's [cards], by its [versionCode]; its [name] is the eyebrow's ("New in KJB 4.2"). */
@Immutable
data class Release(val versionCode: Int, val name: String, val cards: List<WhatsNewCard>)

/** Every release's cards, the newest first. */
val RELEASES: List<Release> = listOf(
    Release(
        19,
        "4.2",
        listOf(
            WhatsNewCard(R.string.whats_new_camp_title, R.string.whats_new_camp_text, R.drawable.ic_local_fire_department, TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_send_title, R.string.whats_new_send_text, R.drawable.ic_send, TryIt.HUDDLE),
            WhatsNewCard(R.string.whats_new_mood_title, R.string.whats_new_mood_text, R.drawable.ic_graphic_eq, TryIt.PLAYER),
            WhatsNewCard(R.string.whats_new_built_title, R.string.whats_new_built_text, R.drawable.ic_explore, TryIt.FOR_YOU),
            WhatsNewCard(R.string.whats_new_lyrics_title, R.string.whats_new_lyrics_text, R.drawable.ic_lyrics, TryIt.LYRICS),
        ),
    ),
)

fun whatsNewFirstSeen(seen: Int, setupDone: Boolean, current: Int): Int? = null

fun whatsNewDue(seen: Int, current: Int, releases: List<Release> = RELEASES): List<Release> = emptyList()

fun whatsNewOpens(due: Boolean, camp: CampPhase, touring: Boolean, focused: Boolean): Boolean = false

@Composable
fun WhatsNewHost(seen: Int, camp: CampPhase, onSettings: ((Settings) -> Settings) -> Unit, current: Int = BuildConfig.VERSION_CODE) = Unit

@Composable
fun WhatsNewSheet(releases: List<Release>, onDismiss: () -> Unit) = Unit

const val CALM_MS: Long = 1_000
