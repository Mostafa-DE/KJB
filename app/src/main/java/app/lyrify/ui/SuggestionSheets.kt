package app.lyrify.ui

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.R
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.player.Suggested
import app.lyrify.player.Undo
import app.lyrify.player.sourceLabel
import app.lyrify.settings.Adventure
import app.lyrify.settings.Settings
import app.lyrify.stats.Fact
import app.lyrify.suggestions.MoodChip
import app.lyrify.suggestions.MoodGraph
import app.lyrify.suggestions.MoodReason
import app.lyrify.suggestions.NOT_NOW_MS
import app.lyrify.suggestions.Reason
import app.lyrify.suggestions.ReasonKind
import app.lyrify.suggestions.Suggestions
import app.lyrify.suggestions.reasonIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

// Suggestions in lists, the player and Up next (SG1, the approved mockup suggest/preview-suggestions-v2.html): the mark
// and the reason on a suggested song, Not now and Never with Undo, Why this?, the player's line, and Autoplay's and Smart
// shuffle's cards in Up next. The pages are in SuggestionScreens.kt.

// The reason in words

/** The month [at] is in, in words ("October"), with its year when it is not this year's. */
private fun monthWords(context: Context, at: Long): String = DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY)

/** The day [at] fell on ("22 November"), with its year when it is not this year's. */
internal fun dayWords(context: Context, at: Long): String = DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE)

/**
 * [reason] in plain words, as the grey line under a suggested song and its Why this? say it ("Often follows Copper Sky"), a
 * song named as [ui]'s lists do; null when it names a song that has left the phone.
 */
internal fun reasonWords(context: Context, reason: Reason, ui: LibraryUi): String? {
    val res = context.resources
    return when (reason) {
        is Reason.Picked -> res.getQuantityString(R.plurals.suggest_reason_picked, reason.times, reason.times, monthWords(context, reason.month))
        is Reason.Played -> res.getQuantityString(R.plurals.suggest_reason_played, reason.times, reason.times, monthWords(context, reason.month))
        is Reason.NotSince -> res.getString(R.string.suggest_reason_not_since, monthWords(context, reason.lastPlayedAt))
        is Reason.Follows -> titleAt(ui, reason.song)?.let { res.getString(R.string.suggest_reason_follows, it) }
        is Reason.Together -> res.getString(if (reason.often) R.string.suggest_reason_together else R.string.suggest_reason_played_together)
        is Reason.NewFrom -> res.getString(R.string.suggest_reason_new_from, reason.artist)
        is Reason.MoreFrom -> res.getString(R.string.suggest_reason_more_from, reason.artist)
        is Reason.LikeArtist -> res.getString(if (reason.often) R.string.suggest_reason_like_artist else R.string.suggest_like_title, reason.artist)
        is Reason.LikedGenre -> res.getString(R.string.suggest_reason_genre, reason.genre)
        is Reason.LikeQueue ->
            if (reason.song == null) res.getString(R.string.suggest_reason_queue, reason.name) else titleAt(ui, reason.song)?.let { res.getString(R.string.suggest_reason_led, reason.name, it) }
        is Reason.SameArtistAs -> titleAt(ui, reason.song)?.let { res.getString(R.string.suggest_reason_same_artist_as, it) }
        is Reason.SameGenreAs -> titleAt(ui, reason.song)?.let { res.getString(R.string.suggest_reason_same_genre_as, it) }
        is Reason.SoundsLike -> titleAt(ui, reason.song)?.let { res.getString(R.string.suggest_reason_sounds_like, it) }
        is Reason.Friends -> res.getQuantityString(R.plurals.suggest_reason_friends, reason.count, reason.count)
        Reason.HeardToEnd -> res.getString(R.string.suggest_reason_heard_to_end)
        Reason.Favourite -> res.getString(R.string.suggest_reason_favourite)
        is Reason.SameArtist -> res.getString(if (reason.sameAlbum) R.string.suggest_reason_same_album else R.string.suggest_reason_same_artist)
        is Reason.SameGenre -> if (reason.sameYears) res.getString(R.string.suggest_reason_genre_years, reason.genre) else reason.genre
        Reason.SameYears -> res.getString(R.string.suggest_reason_same_years)
    }
}

/** [fact] in plain words ("You played this 9 times, last in June"), as [reasonWords]. */
internal fun factWords(context: Context, fact: Fact, ui: LibraryUi): String? = when (fact) {
    is Fact.Times -> context.getString(R.string.suggest_fact_times, formatCount(fact.times), monthWords(context, fact.lastAt))
    is Fact.After -> titleAt(ui, fact.song)?.let { context.getString(R.string.suggest_fact_after, it, formatCount(fact.days)) }
}

/** The mood's [reason] in plain words ("Because you kept Harbour Glass"), as [reasonWords]; null when nothing stood out. */
private fun moodWords(context: Context, reason: MoodReason, ui: LibraryUi): String? {
    val like = reason.path?.let { titleAt(ui, it) }
    return when (reason.kind) {
        ReasonKind.KEPT -> like?.let { context.getString(R.string.suggest_mood_kept, it) }
        ReasonKind.STARTED -> like?.let { context.getString(R.string.suggest_mood_started, it) }
        ReasonKind.KEPT_SONGS -> context.getString(R.string.suggest_mood_kept_songs)
        ReasonKind.EXPLORE -> context.getString(R.string.suggest_mood_explore)
        ReasonKind.CHANGED -> context.getString(R.string.suggest_mood_changed)
        ReasonKind.NONE -> null
    }
}

private fun titleAt(ui: LibraryUi, path: String): String? = ui.library?.song(path)?.let(ui::title)

/** What a suggestion's line and its Why this? say of why it came, with Why this?'s icon. */
private class WhyLine(val words: String, val icon: Int)

private fun whyLine(context: Context, reason: Reason, ui: LibraryUi): WhyLine? = reasonWords(context, reason, ui)?.let { WhyLine(it, reasonIcon(reason)) }

/** Why a song came, once read: its [line], null when nothing stood out. */
private class WhyRead(val line: WhyLine?)

/**
 * Why [item] came into [queue]: the mood's reason, the one kept as a suggestion put it there, or, for a song of a list of
 * suggestions, the reason its page has ([listReason]), read again as each play ends, which can make it untrue. Null while
 * it is read.
 */
@Composable
private fun rememberQueueWhy(queue: Queue, item: QueueItem): WhyRead? {
    val context = LocalContext.current
    val suggestions = rememberSuggestions()
    val ui = rememberLibraryUi() ?: return null
    val library = ui.library ?: return null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if (item.suggested == Suggested.MOOD) {
        val mood by MoodGraph.keeper(context).now.collectAsStateWithLifecycle()
        val reason = mood?.takeIf { it.queueId == queue.id }?.reasons?.get(item.song.path)
        return WhyRead(reason?.let { moodWords(context, it, ui) }?.let { WhyLine(it, R.drawable.ic_graphic_eq) })
    }
    return produceState<WhyRead?>(null, queue.id, item.uid, ui) {
        // The library's path: the queue takes a moved song's new one after the library has it.
        val path = library.resolver.find(item.song)?.path ?: item.song.path
        lifecycle.asPlaysEnd(context) {
            val reason = when {
                item.suggested != null -> suggestions.queueReason(queue.id, path)
                queue.suggests(item) -> suggestions.listReason(queue.source, library, path)
                else -> null
            }
            value = WhyRead(reason?.let { whyLine(context, it, ui) })
        }
    }.value
}

/** Why [item] came into [queue], in words; null while it is read, when nothing stood out, or with Show reasons off. */
@Composable
internal fun rememberReason(queue: Queue, item: QueueItem): String? = if (rememberSettings().suggestions.showReasons) rememberQueueWhy(queue, item)?.line?.words else null

/**
 * Not now (30 days) or Never on [song], then its message with Undo, which lets the song back and takes back [taken] (a
 * queue's suggestion Not now took out with it). A choice that could not be saved says so. Launched on a scope that
 * outlives the sheet or row it came from, so the choice and its Undo are never cut short.
 */
internal suspend fun ToastState.hold(context: Context, suggestions: Suggestions, song: SongRef, never: Boolean, taken: Undo? = null) {
    val res = context.resources
    if (!(if (never) suggestions.never(song) else suggestions.notNow(song))) {
        taken?.undo()
        show(Toast(res.getString(R.string.suggest_not_saved), R.drawable.ic_sync_problem, Tone.ERROR))
        return
    }
    val text = if (never) res.getString(R.string.suggest_nevered) else res.getString(R.string.suggest_snoozed, dayWords(context, System.currentTimeMillis() + NOT_NOW_MS))
    if (!show(Toast(text, if (never) R.drawable.ic_block else R.drawable.ic_snooze, action = res.getString(R.string.player_undo)))) return
    // The queue gets its song back only when the song is really allowed again.
    if (suggestions.allow(song)) taken?.undo() else show(Toast(res.getString(R.string.suggest_not_saved), R.drawable.ic_sync_problem, Tone.ERROR))
}

// Why this?

/** "Autoplay", "Smart shuffle", "Keep this mood", or nothing: where a suggestion in a queue came from. */
@Composable
private fun byWords(by: Suggested?): String? = when (by) {
    Suggested.AUTOPLAY -> stringResource(R.string.suggest_autoplay)
    Suggested.SMART_SHUFFLE -> stringResource(R.string.set_smart_shuffle)
    Suggested.MOOD -> stringResource(R.string.suggest_keep_mood)
    null -> null
}

/** [adventure]'s sentence: how the picks lean. */
@Composable
internal fun mixWords(adventure: Adventure): String = stringResource(
    when (adventure) {
        Adventure.FAMILIAR -> R.string.suggest_mix_familiar
        Adventure.MIX -> R.string.suggest_mix_mix
        Adventure.DISCOVER -> R.string.suggest_mix_discover
    },
)

/** Familiar, Mix and Discover: one setting, in Settings and in Why this?; a tap in either moves both. */
@Composable
internal fun AdventureChoice(adventure: Adventure, modifier: Modifier = Modifier) {
    val store = rememberSettingsStore()
    val scope = rememberCoroutineScope()
    val names = listOf(stringResource(R.string.adventure_familiar), stringResource(R.string.adventure_mix), stringResource(R.string.adventure_discover))
    LyrifySegmented(names, Adventure.entries.indexOf(adventure), { at ->
        scope.launch { store.update { it.copy(suggestions = it.suggestions.copy(adventure = Adventure.entries[at])) } }
    }, modifier)
}

/**
 * Why this? for [song], from a list of suggestions with its row's reason and fact ([place]) or as [item] of [queue]: what
 * counted most, below it what the plays say of the song, the mix with Familiar, Mix and Discover, when it can come
 * back if what brought it leaves out the songs just heard, and Not now and Never, which close it and go to [onHold] (the
 * caller's, whose scope outlives the sheet: [hold]; none for a song not suggested). While the queue is [keeping] a mood it
 * is the mood's drawer, the player having no room: its help, first when [lost].
 */
@Composable
internal fun WhySheet(
    song: Song,
    place: SheetPlace.Suggestion?,
    queue: Queue?,
    item: QueueItem?,
    onDismiss: () -> Unit,
    keeping: Boolean = false,
    lost: Boolean = false,
    onHold: ((never: Boolean) -> Unit)?,
) {
    val context = LocalContext.current
    val suggestions = rememberSuggestions()
    val ui = rememberLibraryUi()
    val adventure = rememberSettings().suggestions.adventure
    val read = if (queue != null && item != null) rememberQueueWhy(queue, item) else ui?.let { WhyRead(reasonIn(place?.why?.let(Json::parseToJsonElement))?.let { reason -> whyLine(context, reason, it) }) }
    val oneIn by produceState<Int?>(null, adventure) { value = suggestions.mix().oneIn }
    val leavesOutHeard = when (item?.suggested) {
        Suggested.MOOD -> false
        null -> if (queue == null || item == null) place?.leavesOutHeard == true else produceState(false, item.uid) { value = queue.suggests(item) && suggestions.leavesOutHeard(queue) }.value
        Suggested.AUTOPLAY, Suggested.SMART_SHUFFLE -> true
    }
    val hold = { never: Boolean ->
        onDismiss()
        onHold?.invoke(never)
    }
    val help = { chip: MoodChip ->
        onDismiss()
        MoodGraph.chip(chip)
    }
    val colors = MaterialTheme.colorScheme
    LyrifySheet(
        onDismiss = onDismiss,
        footer = if (onHold == null) null else ({
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                LyrifyButton(stringResource(R.string.suggest_not_now), { hold(false) }, Modifier.weight(1f), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_snooze)
                LyrifyButton(stringResource(R.string.suggest_never), { hold(true) }, Modifier.weight(1f), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_block)
            }
        }),
    ) {
        if (keeping) Text(stringResource(R.string.suggest_keep_mood), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        if (keeping && lost) {
            ActionRow(R.drawable.ic_replay, stringResource(R.string.suggest_mood_first)) { help(MoodChip.FIRST_SONG) }
            ActionRow(R.drawable.ic_shuffle, stringResource(R.string.suggest_mood_change)) { help(MoodChip.CHANGE_IT_UP) }
        }
        Column {
            Text(stringResource(R.string.suggest_why), style = if (keeping) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            val from = byWords(item?.suggested)
            Text(if (from != null) stringResource(R.string.suggest_why_from, song.title, from) else song.title, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        // A song nobody suggested, in the mood's drawer, has nothing to explain.
        if (onHold != null) {
            SectionTitle(stringResource(R.string.suggest_why_counted))
            read?.let {
                if (it.line == null) {
                    Text(stringResource(R.string.suggest_why_nothing), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Tile(it.line.icon, colors.surfaceContainerHighest, colors.onSurfaceVariant, size = 32.dp)
                        Text(it.line.words, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        place?.fact?.let {
            SectionTitle(stringResource(R.string.suggest_why_plays))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(R.drawable.ic_history, colors.surfaceContainerHighest, colors.onSurfaceVariant, size = 32.dp)
                Text(it, style = MaterialTheme.typography.bodyLarge)
            }
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainerHigh).padding(16.dp),
        ) {
            Text(stringResource(R.string.suggest_mix_now), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(mixWords(adventure), style = MaterialTheme.typography.bodyMedium)
            AdventureChoice(adventure)
            oneIn?.let { Text(stringResource(R.string.suggest_mix_share, it), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        }
        if (leavesOutHeard) Text(stringResource(R.string.suggest_why_fresh), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        if (keeping && !lost) {
            ActionRow(R.drawable.ic_replay, stringResource(R.string.suggest_mood_first)) { help(MoodChip.FIRST_SONG) }
            ActionRow(R.drawable.ic_shuffle, stringResource(R.string.suggest_mood_change)) { help(MoodChip.CHANGE_IT_UP) }
        }
        if (keeping) {
            ActionRow(R.drawable.ic_close, stringResource(R.string.suggest_keep_mood_stop)) {
                onDismiss()
                PlayerGraph.connection(context).keepMood(false)
            }
        }
    }
}

/** Each reason's icon in Why this?. */
private fun reasonIcon(reason: Reason): Int = when (reason) {
    is Reason.Picked, is Reason.Played -> R.drawable.ic_bar_chart
    is Reason.NotSince -> R.drawable.ic_history
    is Reason.Follows, is Reason.Together, is Reason.LikeQueue -> R.drawable.ic_queue_music
    is Reason.NewFrom, is Reason.MoreFrom, is Reason.LikeArtist, is Reason.SameArtist, is Reason.SameArtistAs -> R.drawable.ic_person
    is Reason.SoundsLike -> R.drawable.ic_graphic_eq
    is Reason.Friends -> R.drawable.ic_favorite
    Reason.HeardToEnd -> R.drawable.ic_check
    Reason.Favourite -> R.drawable.ic_favorite_fill
    is Reason.LikedGenre, is Reason.SameGenre, is Reason.SameGenreAs, Reason.SameYears -> R.drawable.ic_album
}

/**
 * Why this? of the song playing, opened from the player's chips ([ExtrasChips]), and Keep this mood's drawer while the
 * queue keeps one.
 */
@Composable
internal fun rememberWhyThis(ui: PlayerUi): WhyThis {
    val context = LocalContext.current
    val toasts = LocalToasts.current
    val suggestions = rememberSuggestions()
    // Not now and Never from Why this? finish here, on the player's scope, after the sheet and the row have gone.
    val scope = rememberCoroutineScope()
    val mood = ui.queue.mood != null
    val keeping = MoodGraph.keeper(context).now.collectAsStateWithLifecycle().value?.takeIf { it.queueId == ui.queue.id }
    val lost = keeping?.chips == true
    val shown = remember(ui.item.uid) { mutableStateOf(false) }
    val song = ui.song
    if (shown.value && song != null) {
        WhySheet(
            song,
            place = null,
            ui.queue,
            ui.item,
            onDismiss = { shown.value = false },
            keeping = mood,
            lost = lost,
            onHold = if (ui.queue.suggests(ui.item)) ({ never -> scope.launch { toasts.hold(context, suggestions, song.ref, never) } }) else null,
        )
    }
    val known by rememberUpdatedState(song != null)
    val early by rememberUpdatedState(lost)
    return remember(shown) {
        object : WhyThis {
            override val lost: Boolean get() = early

            // Before the song is known there is no drawer to open, and none opens later by itself.
            override fun open() {
                shown.value = known
            }
        }
    }
}

// The player and Up next

/**
 * As Autoplay's first song comes on after the queue's end, the message says so, with Turn off: once per song, wherever
 * KJB is in view (the shell keeps this, [rememberOwnNow]), only for a song that has just come on.
 */
@Composable
internal fun AutoplayMessage(ui: PlayerUi?) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val store = rememberSettingsStore()
    // The song already told about, kept over a turn of the phone so the message never comes twice.
    var told by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(ui?.item?.uid) {
        val now = ui ?: return@LaunchedEffect
        val before = now.queue.items.getOrNull(now.queue.items.indexOfFirst { it.uid == now.item.uid } - 1)
        if (now.item.suggested != Suggested.AUTOPLAY || before == null || before.suggested == Suggested.AUTOPLAY) return@LaunchedEffect
        if (now.item.uid == told || now.positionMs > TOOK_OVER_MS) return@LaunchedEffect
        told = now.item.uid
        val name = now.queue.name ?: sourceLabel(context, now.queue.source, now.queue.items.size)
        if (toasts.show(Toast(resources.getString(R.string.suggest_autoplay_took_over, name), R.drawable.ic_explore, action = resources.getString(R.string.suggest_turn_off)))) {
            store.update { it.copy(suggestions = it.suggestions.copy(autoplay = false)) }
        }
    }
}

/** Autoplay's message shows only for a song that has just come on. */
private const val TOOK_OVER_MS = 5_000L

/** A card of Up next: its [icon] (with the suggestion [badge]), title, [line] and a [trailing] control. */
@Composable
private fun UpNextCard(icon: Int, badge: Boolean, title: String, line: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.padding(horizontal = ScreenPadding, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainerHigh).padding(12.dp),
    ) {
        Box {
            Tile(icon, LocalBrandColors.current.suggestionContainer, LocalBrandColors.current.suggestion, size = 40.dp)
            if (badge) SuggestionBadge(Modifier.align(Alignment.BottomEnd))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}

/** Up next's first card while Smart shuffle is on: about 1 song in so many is a suggestion, and how fresh it stays. */
@Composable
internal fun SmartShuffleCard() {
    val suggestions = rememberSuggestions()
    val mix by produceState<Int?>(null) { value = suggestions.mix().oneIn }
    UpNextCard(R.drawable.ic_shuffle, badge = true, stringResource(R.string.suggest_smart_card), stringResource(R.string.suggest_smart_card_line, mix ?: DEFAULT_ONE_IN))
}

private const val DEFAULT_ONE_IN = 3

/** Where [queue]'s own songs end: the line, then Autoplay's card with its switch, one TalkBack stop like a Settings switch. */
@Composable
internal fun AutoplayCard(queue: Queue) {
    val context = LocalContext.current
    val store = rememberSettingsStore()
    val scope = rememberCoroutineScope()
    val on = rememberSettings().suggestions.autoplay
    val name = queue.name ?: sourceLabel(context, queue.source, queue.items.size)
    Column {
        Text(
            stringResource(R.string.suggest_ends_here, name),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 8.dp),
        )
        UpNextCard(
            R.drawable.ic_explore,
            badge = false,
            stringResource(R.string.suggest_autoplay),
            stringResource(if (on) R.string.suggest_autoplay_card else R.string.suggest_autoplay_card_off, name),
            Modifier.toggleable(on, role = Role.Switch) { value -> scope.launch { store.update { it.copy(suggestions = it.suggestions.copy(autoplay = value)) } } },
        ) { LyrifySwitch(on) }
    }
}
