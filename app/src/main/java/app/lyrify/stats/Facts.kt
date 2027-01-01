package app.lyrify.stats

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.albumKey
import app.lyrify.player.SourceKind
import app.lyrify.suggestions.Weights
import app.lyrify.suggestions.copyTitles
import app.lyrify.suggestions.dayOf
import app.lyrify.suggestions.earlySkip
import app.lyrify.suggestions.heardToEnd
import app.lyrify.suggestions.music
import app.lyrify.suggestions.othersChose
import app.lyrify.suggestions.searching
import app.lyrify.suggestions.sessionOver
import app.lyrify.suggestions.startedBy
import java.time.LocalDate
import java.time.ZoneId
import java.util.Optional

/** Something counted in a song's plays, for a list's row or From your plays. It changes no suggestion, and is no reason for one. */
sealed interface Fact {
    /** "You played this 9 times, last in June": [times] as Song info counts them, the last at [lastAt]. */
    data class Times(val times: Int, val lastAt: Long) : Fact

    /**
     * "You played this after Copper Sky on 6 days": picked by hand right after the song at [song] was heard to its end. The
     * last of those picks, at [lastAt], is not said, so two that say the same are equal whatever theirs.
     */
    data class After(val song: String, val days: Int, val lastAt: Long = 0) : Fact {
        override fun equals(other: Any?): Boolean = other is After && song == other.song && days == other.days

        override fun hashCode(): Int = listOf(song, days).hashCode()
    }
}

private const val DAY_MS = 86_400_000L

/** Before it went quiet a song was heard to its end this often, on this many days within [FACT_WITHIN_MS]. */
private const val FACT_PLAYS = 6
private const val FACT_DAYS = 4
private const val FACT_WITHIN_MS = 90 * DAY_MS

/** Quiet this long, with something else heard on this many days of it. */
private const val FACT_QUIET_MS = 60 * DAY_MS
private const val FACT_QUIET_DAYS = 10

/** Picked after the same song on this many days, and on at least half of those on which anything was picked after that one. */
private const val FACT_AFTER_DAYS = 6

/**
 * The facts of [library]'s songs at [of] by their paths, [Fact.Times] first: counted in [plays] (the whole log, quick skips
 * and imports too) up to [now], days where the play was, else in [zone]. None for a song skipped early twice or more since it was
 * last heard to its end, a search's skips left out.
 */
fun facts(plays: List<LoggedPlay>, library: Library, zone: ZoneId, now: Long, of: Set<String>): Map<String, List<Fact>> {
    val sorted = plays.filterNot { it.imported }.sortedBy { it.startedAt }
    val imports = plays.filter { it.imported }
    // By the id hint of the latest play at each path, as Song info finds them: a play may have none.
    val refs = (sorted + imports).filterNot { it.isShort }.sortedBy { it.startedAt }.associate { it.song.path to it.song }
    val found = HashMap<String, Optional<Song>>()
    val songOf = { play: LoggedPlay -> found.getOrPut(play.song.path) { Optional.ofNullable(library.resolver.find(refs[play.song.path] ?: play.song)?.takeIf { music(library, it) }) }.orElse(null) }
    val searching = searching(sorted, songOf, library, Weights())
    // The last time on each day the user heard something of their own.
    val listened = HashMap<LocalDate, Long>()
    val mine = HashMap<String, ArrayList<LoggedPlay>>()
    val skips = HashMap<String, Int>()
    // By the song before it, the last pick on each day.
    val after = HashMap<String, HashMap<String, HashMap<LocalDate, Long>>>()
    // The days on which anything was picked by hand right after each song, were it skipped at once.
    val picked = HashMap<String, HashSet<LocalDate>>()
    for ((i, play) in sorted.withIndex()) {
        val own = play.startedAt <= now && !othersChose(play)
        // One still going says nothing until it counts.
        val going = play.start != null && play.end == null && !play.counted
        val before = sorted.getOrNull(i - 1)?.takeIf { own && !going && startedBy(play) == StartedBy.PICKED && !othersChose(it) && !sessionOver(it, play.startedAt) }
        val led = before?.let(songOf)?.takeIf { heardOut(before, it) }
        if (led != null) picked.getOrPut(led.path) { HashSet() } += dayOf(play.startedAt, play.zoneOffsetMinutes, zone)
        val song = songOf(play) ?: continue
        val out = heardOut(play, song)
        if (out && own) listened[dayOf(play.startedAt, play.zoneOffsetMinutes, zone)] = play.startedAt
        if (song.path !in of || going) continue
        mine.getOrPut(song.path) { ArrayList() } += play
        if (out && play.startedAt <= now) skips.remove(song.path)
        if (!own) continue
        if (earlySkip(play, song.durationMs)) {
            if (!searching[i]) skips.merge(song.path, 1, Int::plus)
            continue
        }
        if (led == null || together(led, before, song, play)) continue
        after.getOrPut(song.path) { HashMap() }.getOrPut(led.path) { HashMap() }[dayOf(play.startedAt, play.zoneOffsetMinutes, zone)] = play.startedAt
    }
    val importsOf = imports.filter { it.counted }.groupBy { songOf(it)?.path }
    return of.filter { (skips[it] ?: 0) < 2 }.mapNotNull(library::song).associate { song ->
        song.path to listOfNotNull(
            timesOf(song, mine[song.path].orEmpty(), importsOf[song.path].orEmpty(), listened, zone, now),
            after[song.path]?.entries
                ?.filter { (led, days) -> days.size >= FACT_AFTER_DAYS && days.size * 2 >= picked.getValue(led).size && (copyTitles(song, library) intersect library.song(led)?.let { copyTitles(it, library) }.orEmpty()).isEmpty() }
                ?.maxWithOrNull(compareBy({ it.value.size }, { it.value.keys.max() }, { it.key }))
                ?.let { (led, days) -> Fact.After(led, days.size, days.values.max()) },
        )
    }.filterValues { it.isNotEmpty() }
}

/** Whether [play] of [song] was heard to its end; one from before 3.1.1 when it counted. */
private fun heardOut(play: LoggedPlay, song: Song): Boolean = if (play.start == null) play.counted else heardToEnd(play, song.durationMs)

/** Whether something else than the user put [song] after [led]: one album, one playlist (or one that is not known), a list KJB suggested. */
private fun together(led: Song, before: LoggedPlay, song: Song, play: LoggedPlay): Boolean {
    val (from, to) = before.start to play.start
    return (albumKey(song) != null && albumKey(led) == albumKey(song)) ||
        (to?.source == SourceKind.PLAYLIST && (from == null || (from.source == SourceKind.PLAYLIST && (from.playlistId == null || to.playlistId == null || from.playlistId == to.playlistId)))) ||
        (to?.source == SourceKind.SUGGESTIONS && from?.source == SourceKind.SUGGESTIONS)
}

/** Whether [play] of a song [durationMs] long ends its quiet: it counted, or was no early skip. */
internal fun endsQuiet(play: LoggedPlay, durationMs: Long): Boolean = play.counted || !earlySkip(play, durationMs)

/**
 * [Fact.Times] of [song] by its [plays] and [imports], its number and last play as in Song info, a Camp's and an import's
 * too: [FACT_PLAYS] at least. The user's own plays heard to the end earn it, as many of them on [FACT_DAYS] days. None once
 * a later play that did not count ended the quiet ([endsQuiet]).
 */
private fun timesOf(song: Song, plays: List<LoggedPlay>, imports: List<LoggedPlay>, listened: Map<LocalDate, Long>, zone: ZoneId, now: Long): Fact.Times? {
    val last = (plays.filter { endsQuiet(it, song.durationMs) } + imports).maxByOrNull { it.startedAt } ?: return null
    if (!last.counted || now - last.startedAt < FACT_QUIET_MS) return null
    val loved = plays.filter { it.startedAt >= last.startedAt - FACT_WITHIN_MS && !othersChose(it) && heardOut(it, song) }
    if (loved.size < FACT_PLAYS || loved.distinctBy { dayOf(it.startedAt, it.zoneOffsetMinutes, zone) }.size < FACT_DAYS || listened.count { it.value > last.startedAt } < FACT_QUIET_DAYS) return null
    // Heard to its end is not counted yet where Settings has a play count later.
    return Fact.Times(plays.count { it.counted } + imports.size, last.startedAt).takeIf { it.times >= FACT_PLAYS }
}
