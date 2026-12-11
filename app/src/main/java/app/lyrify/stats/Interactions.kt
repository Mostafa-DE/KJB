package app.lyrify.stats

import app.lyrify.library.SongRef
import app.lyrify.library.search.fold
import app.lyrify.suggestions.InteractionSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.datetime.toKotlinTimeZone
import java.time.ZoneId
import app.lyrify.suggestions.Interaction as SuggestionsInteraction
import app.lyrify.suggestions.InteractionKind as SuggestionsKind

// The interaction log (plan 0b, decided 2026-11-22): what the user does in KJB besides playing, each with its time and
// the phone's time zone then. Kept in `plays.db` beside the plays and in backups with them; it never leaves the phone
// otherwise. Logcat gets counts and exception names only, never a search's words, a song or a name.

/**
 * Notes the interactions as they happen, in order, in [scope], so a screen never waits for `plays.db`: each with the
 * time it happened, later than the one before (two never share a time), and the time zone then ([zone]).
 *
 * A search is noted once. A result tapped on the same words (case and accents aside) within [SEARCH_GOES_ON_MS] of it is
 * its result; another result tapped on them after that is a search of its own, and the search key or View all on them
 * again adds nothing. Removing a search from Recent searches forgets the words of every search of those words.
 */
class InteractionLog(
    private val store: PlayLogStore,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val log: (String) -> Unit = {},
) : InteractionsQuery, InteractionSource {
    private val work = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** The time given to the last interaction noted. */
    private var last = 0L

    /** The search noted last, whose result a tap on its words soon after is; none once its words are forgotten. */
    private var search: Interaction? = null

    init {
        scope.launch { for (job in work) job() }
    }

    /** A search for [words], with the [result] tapped (none: the search key or View all). Blank words are no search. */
    fun searched(words: String, result: Target? = null) {
        val typed = words.trim().takeIf(String::isNotEmpty) ?: return
        val now = now()
        work.trySend {
            val going = search?.takeIf { now.at - it.at <= SEARCH_GOES_ON_MS && it.words?.let(::fold) == fold(typed) }
            val noted = when {
                going == null -> interaction(now, InteractionKind.SEARCH, result, typed)
                result == null -> null
                going.target == null -> going.copy(target = result)
                else -> interaction(now, InteractionKind.SEARCH, result, typed)
            }
            if (noted != null) {
                search = noted
                note(noted)
            }
        }
    }

    /** An album's, an artist's or a playlist's page opened, or a song's Song info. */
    fun opened(target: Target) {
        val now = now()
        work.trySend { note(interaction(now, InteractionKind.OPEN, target)) }
    }

    /** The user turned to the lyrics of the song at [path]. */
    fun lyrics(path: String) {
        val now = now()
        work.trySend { note(interaction(now, InteractionKind.LYRICS, Target(TargetKind.SONG, path))) }
    }

    /** A search removed from Recent searches: the words of every search of [words] are forgotten, the searches kept. */
    fun forget(words: String) {
        val folded = fold(words)
        work.trySend {
            if (search?.words?.let(::fold) == folded) search = null
            val searches = store.interactions()?.filter { it.kind == InteractionKind.SEARCH && it.words?.let(::fold) == folded }
            if (searches == null || !store.forget(searches.map { it.at })) log("interactions: search words not forgotten")
        }
    }

    override suspend fun interactions(from: Long?, until: Long?): List<Interaction> = store.interactions(from, until).orEmpty()

    /**
     * What Suggestions read (suggestions/Sources.kt): a song tapped in Search's results, a song's Song info, an album's or
     * an artist's page and a song's lyrics. A search's words, folders and playlists never go there.
     */
    override suspend fun since(from: Long): List<SuggestionsInteraction> = interactions(from).mapNotNull { interaction ->
        val target = interaction.target ?: return@mapNotNull null
        SuggestionsInteraction(
            interaction.at,
            when (interaction.kind to target.kind) {
                InteractionKind.SEARCH to TargetKind.SONG -> SuggestionsKind.SEARCH_PICK
                InteractionKind.OPEN to TargetKind.SONG -> SuggestionsKind.SONG_OPENED
                InteractionKind.OPEN to TargetKind.ALBUM -> SuggestionsKind.ALBUM_OPENED
                InteractionKind.OPEN to TargetKind.ARTIST -> SuggestionsKind.ARTIST_OPENED
                InteractionKind.LYRICS to TargetKind.SONG -> SuggestionsKind.LYRICS_OPENED
                else -> return@mapNotNull null
            },
            song = SongRef(target.key).takeIf { target.kind == TargetKind.SONG },
            album = target.key.takeIf { target.kind == TargetKind.ALBUM },
            artist = target.key.takeIf { target.kind == TargetKind.ARTIST },
        )
    }

    /** When something happened: the clock, and how far the phone's time zone was ahead of UTC then. */
    private class Moment(val at: Long, val zoneOffsetMinutes: Int)

    private fun now(): Moment = clock().let { at -> Moment(at, zoneOffsetMinutes(zone().toKotlinTimeZone(), at)) }

    /** An interaction that happened [then], at a time after the last one's. */
    private fun interaction(then: Moment, kind: InteractionKind, target: Target?, words: String? = null): Interaction {
        last = maxOf(then.at, last + 1)
        return Interaction(last, kind, then.zoneOffsetMinutes, target, words)
    }

    private suspend fun note(interaction: Interaction) {
        if (!store.note(interaction)) log("interactions: one not written")
    }

    companion object {
        /** How long after a search a result tapped on its words is that search's result. */
        const val SEARCH_GOES_ON_MS: Long = 10 * 60_000
    }
}
