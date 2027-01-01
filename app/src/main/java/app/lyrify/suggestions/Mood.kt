package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import java.time.Instant
import java.time.ZoneId
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

// Keep this mood's session learner (KJB 4.2, items 131 to 133; council of 2026-11-26): from a seed song, a set of songs
// it learns from (the songs the user keeps, weighted, older ones fading), the songs rejected kept apart, picks ranked
// again after every play, a little exploration, and a way back when the user keeps skipping. It learns for the session
// only: the long-term taste (Taste.kt) never takes a session's skips. Pure.

/** How a play in a mood session was heard, with what it says about its song ([weight]): the strongest first. */
enum class Heard(val weight: Double) {
    /** Played again on purpose ([LoggedPlay.replay]: picked again right after, or sent back to its start). */
    REPLAYED(2.0),

    /** Heard to its end, or nearly. */
    KEPT(1.0),

    /** Skipped late, past [Weights.lateSkipShare] of it: almost a keep. */
    LATE_SKIP(0.3),

    /** Skipped between an early skip and a late one. */
    MID_SKIP(-0.3),

    /** Skipped at once ([earlySkip]). */
    EARLY_SKIP(-1.0),
}

/**
 * How [play] of a song [durationMs] long was heard: a replay (unless it was skipped at once), heard to its end, or skipped
 * early, mid or late by Next or a jump to another song; null for a play that says nothing (Previous, a stop, an end
 * unknown, a song that played to its end with less than [Weights.heardShare] of it heard).
 */
fun heardOf(play: LoggedPlay, durationMs: Long, weights: Weights = Weights()): Heard? {
    val end = play.end ?: return null
    val skipped = end.how == PlayEnd.NEXT || end.how == PlayEnd.JUMP
    return when {
        skippedEarly(play, durationMs, weights) -> Heard.EARLY_SKIP
        play.replay -> Heard.REPLAYED
        heardToEnd(play, durationMs, weights) -> Heard.KEPT
        !skipped -> null
        shareHeard(play, durationMs) >= weights.lateSkipShare -> Heard.LATE_SKIP
        else -> Heard.MID_SKIP
    }
}

/** Whether [play] went back [SEEK_BACK_MS] or more somewhere and was listened on from there for [LISTENED_ON_MS]: a small keep. */
fun seekedBack(play: LoggedPlay): Boolean {
    val end = play.end?.atMs ?: return false
    return play.seeks.any { it.fromMs - it.toMs >= SEEK_BACK_MS && end - it.toMs >= LISTENED_ON_MS }
}

private const val SEEK_BACK_MS: Long = 10_000
private const val LISTENED_ON_MS: Long = 15_000

/** What happened in a mood session, as the session learns it. */
sealed interface MoodEvent {
    /**
     * A song played and was [heard] so; [heardLately]: played in the 7 days before; [seekBack]: [seekedBack]; [picked]: the
     * user picked it by hand in the mood's queue, so once kept it takes most of the session over, as the first song kept
     * after a run of early skips does.
     */
    data class Played(val path: String, val heard: Heard, val heardLately: Boolean = false, val seekBack: Boolean = false, val picked: Boolean = false) : MoodEvent

    /** Made a favourite during the session. */
    data class Loved(val path: String) : MoodEvent

    /** "Not now" (30 days out of suggestions): a rejection too. */
    data class NotNow(val path: String) : MoodEvent

    /** "Never suggest this": out, with nothing learned about the mood. */
    data class Never(val path: String) : MoodEvent
}

/**
 * Why the mood picked a song: like a song kept, like the song it started from, like the songs kept together, a little
 * different, or a new start; [NONE] when nothing stood out.
 */
enum class ReasonKind { KEPT, STARTED, KEPT_SONGS, EXPLORE, CHANGED, NONE }

/** Why a song came: [kind], and the song it is like ([path]; only for one it names). */
data class MoodReason(val kind: ReasonKind, val path: String?)

/** A song the mood offers, the [chance] it had in its draw, whether it explores, [reason], and the similarity it came from ([sim]). */
data class MoodPick(val song: Song, val chance: Double, val explore: Boolean, val reason: MoodReason, val sim: SimKind = SimKind.METADATA)

/**
 * One Keep this mood session from [seed] (a path): the songs it learns from ([exemplars], each with its weight), the
 * songs rejected ([rejected], each with how strongly, fading), the song it leans on and whose genre it keeps to ([lead]: the
 * seed, or the first song kept after a run of early skips), the songs it never offers again this session ([banned])
 * and the ones [played], the explorations offered ([explored]), early skips in a row ([skipStreak]), keeps since it last
 * lost its way ([keeps], how sure it is), explorations skipped early ([exploreSkips]), how much [lead] itself still
 * counts ([anchor]), whether the recovery chips are offered ([chips]) and whether Change it up started it again
 * ([changed]); with a sound similarity, whether its first pick is the sound's ([soundFirst], drawn at the start: the two
 * sides take turns, item 136); and whether [seed] is the song the user [started] with, not one that took its place.
 */
data class MoodSession(
    val seed: String,
    val exemplars: Map<String, Double>,
    val lead: String = seed,
    val rejected: Map<String, Double> = emptyMap(),
    val banned: Set<String> = emptySet(),
    val played: List<String> = emptyList(),
    val explored: Set<String> = emptySet(),
    val skipStreak: Int = 0,
    val keeps: Int = 0,
    val exploreSkips: Int = 0,
    val anchor: Double = ANCHOR,
    val chips: Boolean = false,
    val changed: Boolean = false,
    val soundFirst: Boolean = false,
    val started: Boolean = true,
) {
    /** The session after [event]. */
    fun after(event: MoodEvent): MoodSession = when (event) {
        is MoodEvent.Played -> played(event)
        is MoodEvent.Loved -> copy(exemplars = strongest(exemplars + (event.path to (exemplars[event.path] ?: 0.0) + LOVE)))
        is MoodEvent.NotNow -> copy(rejected = rejected + (event.path to max(rejected[event.path] ?: 0.0, NOT_NOW)), banned = banned + event.path)
        is MoodEvent.Never -> copy(banned = banned + event.path)
    }

    private fun played(event: MoodEvent.Played): MoodSession {
        val path = event.path
        val weight = when {
            event.heard == Heard.EARLY_SKIP && event.heardLately -> -FAMILIAR_SKIP
            event.seekBack && event.heard != Heard.REPLAYED -> event.heard.weight + SEEK_BACK
            else -> event.heard.weight
        }
        val found = chips && weight > 0
        val taken = found || (event.picked && weight > 0)
        val faded = exemplars.mapValues { it.value * DECAY * (if (taken) PICKED_KEEPS else 1.0) }
        val fading = rejected.mapValues { it.value * REJECTION_FADE }.filterValues { it >= REJECTION_FLOOR }
        val early = event.heard == Heard.EARLY_SKIP
        val kept = event.heard == Heard.KEPT || event.heard == Heard.REPLAYED
        val streak = when {
            early -> skipStreak + 1
            weight > 0 -> 0
            else -> skipStreak
        }
        val lost = streak >= RECOVER_AT
        return copy(
            exemplars = when {
                taken -> strongest(faded + (path to PICK))
                weight > 0 -> strongest(faded + (path to (faded[path] ?: 0.0) + weight))
                else -> faded
            },
            lead = if (found) path else lead,
            rejected = if (weight < 0) fading + (path to max(fading[path] ?: 0.0, -weight)) else fading,
            banned = if (early) banned + path else banned,
            played = played + path,
            skipStreak = streak,
            keeps = if (streak >= UNSETTLE_AT) 0 else keeps + (if (kept) 1 else 0),
            exploreSkips = exploreSkips + (if (early && path in explored) 1 else 0),
            anchor = if (lost) LOOSE_ANCHOR else if (weight > 0) ANCHOR else anchor,
            chips = lost,
            changed = changed && !kept && !found,
        )
    }

    /** The explorations among [picks] noted, so their skips count against exploring. */
    fun offered(picks: List<MoodPick>): MoodSession = copy(explored = explored + picks.filter { it.explore }.map { it.song.path })

    /** After a pause of half an hour or more: the rejections, the skips in a row and how sure it was let go, what it learned from kept. */
    fun rested(): MoodSession = copy(rejected = emptyMap(), skipStreak = 0, keeps = 0, chips = false, anchor = ANCHOR)

    /**
     * "More like the first song": back to the seed alone, what was rejected and played kept; a seed no longer in [library]
     * gives way to the song [playing], and null when that is gone too.
     */
    fun firstSong(library: Library, playing: String?): MoodSession? {
        val from = library.song(seed) ?: playing?.let(library::song) ?: return null
        return copy(seed = from.path, exemplars = mapOf(from.path to SEED), lead = from.path, anchor = ANCHOR, skipStreak = 0, chips = false, changed = false, started = started && from.path == seed)
    }

    /**
     * "Change it up": a new start from the song in [context] least like [lead] among the ones the user likes most (half
     * each), what was rejected and played kept; with [lead] gone from the library, least like the song [playing], or else the
     * seed. Null when those are gone too, or no song is left to start from.
     */
    fun changeItUp(context: MoodContext, playing: String?): MoodSession? {
        val from = context.library.song(lead) ?: playing?.let(context.library::song) ?: context.library.song(seed) ?: return null
        val next = candidates(this, context).maxByOrNull { song -> CHANGE_AWAY * (1 - context.likeness.sim(from, song)) + (1 - CHANGE_AWAY) * context.liking(song) } ?: return null
        return copy(seed = next.path, exemplars = mapOf(next.path to SEED), lead = next.path, banned = banned + seed, anchor = ANCHOR, skipStreak = 0, keeps = 0, chips = false, changed = true, started = false)
    }

    /** Keeps the [EXEMPLARS] strongest of [weights]. */
    private fun strongest(weights: Map<String, Double>): Map<String, Double> =
        if (weights.size <= EXEMPLARS) weights else weights.entries.sortedByDescending { it.value }.take(EXEMPLARS).associate { it.key to it.value }

    /**
     * Which similarity the pick at [slot] comes from: with [context]'s sound one, the sound's and the metadata's take
     * turns slot by slot, from the side [soundFirst] says, so their early skips can be compared (item 136); else metadata.
     */
    fun sideAt(slot: Int, context: MoodContext): SimKind = when {
        context.sound == null -> SimKind.METADATA
        (slot % 2 == 0) == soundFirst -> SimKind.SOUND
        else -> SimKind.METADATA
    }

    /** Whether the pick at [slot] (0: the first after the seed) explores: never in the first two, then one in [EXPLORE_EVERY], none once lost. */
    fun explores(slot: Int): Boolean = slot >= FIRST_EXPLORE && (slot + 1) % EXPLORE_EVERY == 0 && exploreSkips < EXPLORE_SKIPS && skipStreak < UNSETTLE_AT

    companion object {
        /** A session from [seed]. */
        fun start(seed: String): MoodSession = MoodSession(seed, mapOf(seed to SEED))

        private const val SEED = 3.0
        private const val PICK = 2.0
        private const val PICKED_KEEPS = 0.3
        private const val LOVE = 1.5
        private const val SEEK_BACK = 0.3
        private const val NOT_NOW = 1.0
        private const val FAMILIAR_SKIP = 0.3
        private const val DECAY = 0.85
        private const val EXEMPLARS = 12
        private val REJECTION_FADE = 2.0.pow(-1.0 / 3)
        private const val REJECTION_FLOOR = 0.05
        const val ANCHOR = 0.15
        private const val LOOSE_ANCHOR = 0.05
        private const val UNSETTLE_AT = 2
        private const val RECOVER_AT = 3
        private const val FIRST_EXPLORE = 2
        private const val EXPLORE_EVERY = 6
        private const val EXPLORE_SKIPS = 2
        private const val CHANGE_AWAY = 0.5
    }
}

/**
 * What a mood session ranks with: [library], [likeness] (version A), the long-term [taste] (a small part of each score),
 * the songs to [avoid] (the queue's, those held out), the time [now] in [zone] for the time of day, a soft hint learned
 * from the user's own plays (item 131), and [sound], version B ([SoundLikeness]) once the song that leads is analysed.
 */
class MoodContext(val library: Library, val likeness: Likeness, val taste: Taste, val avoid: Set<String>, val now: Long, val zone: ZoneId, val sound: Similarity? = null) {
    /** The similarity of [side]: version A for metadata, B for sound when there is one. */
    fun similarity(side: SimKind): Similarity = if (side == SimKind.SOUND) sound ?: likeness else likeness

    private val part = partOfDay(Instant.ofEpochMilli(now).atZone(zone).hour)

    /** The hint counts only once the user has [HOUR_KEEPS] plays at this time of day. */
    private val hourly = taste.songs.values.sumOf { it.byPart[part] } >= HOUR_KEEPS

    /** How much the user likes [song] in the long run, 0 to 1. */
    fun liking(song: Song): Double = taste.score(song.path).coerceIn(0.0, TASTE_CAP) / TASTE_CAP

    /** How much [song] is one for this time of day, 0 to 1 (0.5 when it cannot tell); 0 while the hint does not count. */
    fun hour(song: Song): Double {
        if (!hourly) return 0.0
        val parts = taste.songs[song.path]?.byPart ?: return NEUTRAL
        val total = parts.sum()
        if (total < HOUR_SONG_PLAYS) return NEUTRAL
        return (parts[part].toDouble() / total * PARTS_OF_DAY).coerceAtMost(2.0) / 2
    }

    private companion object {
        const val HOUR_KEEPS = 30
        const val HOUR_SONG_PLAYS = 3
        const val NEUTRAL = 0.5
        const val TASTE_CAP = 5.0
    }
}

/** The songs a session may offer: the library's music, none banned, played, to avoid, the seed or [heldBySkips]. */
private fun candidates(session: MoodSession, context: MoodContext): List<Song> = context.library.songs.filter { song ->
    song.path != session.seed && song.path !in session.banned && song.path !in context.avoid && song.path !in session.played &&
        music(context.library, song) && !heldBySkips(context.taste.songs[song.path], context.taste.now)
}

/**
 * Every song [session] may offer now with its score by the similarity of [side], the best first: how like the songs it
 * learns from it is (their weights' mean), how like the one that leads ([MoodSession.anchor]), a little long-term taste and
 * time of day; less for being like a song rejected, and for a song played lately. While the leader's family of genres holds enough
 * songs and the session has not lost its way, a song of another known family is left out (an unknown genre stays in),
 * for either side; [moodPicks] turns to those only when no song here fits.
 */
fun moodScores(session: MoodSession, context: MoodContext, side: SimKind = SimKind.METADATA): List<Pair<Song, Double>> =
    moodRanked(session, context, side).songs.map { it.song to it.score }

/**
 * The songs a session may offer, the best first, and the songs it knows ([known], by path) that each is like; [others],
 * the best first too, are those of other families while it holds to the leader's.
 */
private class MoodRanking(val known: List<String>, val songs: List<MoodScored>, others: Lazy<List<MoodScored>>) {
    val others: List<MoodScored> by others
}

/** A song's [score]: what being like each of the songs known gave ([alike], in their order), and all that spoke for it ([pluses]). */
private class MoodScored(val song: Song, val score: Double, val alike: DoubleArray, val pluses: Double)

/** [moodScores] with what gave each song its score, for its reason. */
private fun moodRanked(session: MoodSession, context: MoodContext, side: SimKind): MoodRanking {
    val library = context.library
    val alike = context.similarity(side)
    val lead = library.song(session.lead)
    val holds = lead != null && !session.chips && !session.changed && context.likeness.familySongs(lead) >= GENRE_POOL
    val exemplars = session.exemplars.mapNotNull { (path, weight) -> library.song(path)?.let { it to weight } }
    val total = exemplars.sumOf { it.second }
    // The leader counts by its anchor too, also once it is no longer among the songs learned from.
    val known = (exemplars.map { it.first } + listOfNotNull(lead)).distinctBy { it.path }
    val shares = known.map { song -> (if (total > 0) FIT * (session.exemplars[song.path] ?: 0.0) / total else 0.0) + if (song.path == session.lead) session.anchor else 0.0 }
    val rejected = session.rejected.mapNotNull { (path, weight) -> library.song(path)?.let { it to weight } }
    val (far, near) = candidates(session, context).partition { holds && context.likeness.genre(lead, it) == 0.0 }
    fun ranked(some: List<Song>) = some.map { song ->
        val gave = DoubleArray(known.size) { shares[it] * alike.sim(known[it], song) }
        val against = rejected.maxOfOrNull { (other, weight) -> weight * alike.sim(other, song) } ?: 0.0
        val lately = if (song.path in context.taste.recentPaths) LATELY else 0.0
        val pluses = gave.sum() + TASTE * context.liking(song) + HOUR * context.hour(song)
        MoodScored(song, pluses - AGAINST * against - lately, gave, pluses)
    }.sortedWith(compareByDescending<MoodScored> { it.score }.thenBy { it.song.path })
    return MoodRanking(known.map { it.path }, ranked(near), lazy { ranked(far) })
}

/**
 * [count] picks for [session] after [before] (the songs before them, the latest last), the first at [firstSlot] of the
 * session: each from the ranking of its slot's side ([MoodSession.sideAt]), drawn from the best that fit the artist and
 * album rules, the surer the session the more it keeps to the best ([MoodSession.keeps]), or, at an exploration slot
 * ([MoodSession.explores]), from the ones a little further down, the less played likelier. With no song of the leader's
 * family left that fits, from the closest [count] others, which claim no reason; with none of those either, an artist
 * comes again sooner, as late as can be, as in the lists. Each with the chance it had, its reason and its side.
 */
@Suppress("LongParameterList")
fun moodPicks(session: MoodSession, context: MoodContext, before: List<Song>, count: Int, random: Random, firstSlot: Int): List<MoodPick> {
    val rankings = SimKind.entries.associateWith { side -> lazy { moodRanked(session, context, side) } }
    val songs = before.toMutableList()
    val used = HashSet<String>()
    val picks = ArrayList<MoodPick>()
    val sure = 1 + min(MAX_SURE, session.keeps * SURE_STEP)
    for (i in 0 until count) {
        val side = session.sideAt(firstSlot + i, context)
        val ranking = rankings.getValue(side).value
        val open = { song: Song -> song.path !in used && fits(song, songs, null, context.library) }
        val band = ranking.songs.drop(EXPLORE_FROM).take(EXPLORE_BAND).map { it.song }.filter(open)
        val pick = if (session.explores(firstSlot + i) && band.isNotEmpty()) {
            val weights = band.map { 1.0 / (1 + (context.taste.songs[it.path]?.counted ?: 0)) }
            val at = drawn(weights, random)
            MoodPick(band[at], weights[at] / weights.sum(), explore = true, MoodReason(ReasonKind.EXPLORE, null), side)
        } else {
            // Below 0 any song will do, also one more of the same album.
            val top = (ARTIST_GAP downTo -1).firstNotNullOfOrNull { gap ->
                val fit = { it: MoodScored -> it.song.path !in used && (gap < 0 || fits(it.song, songs, null, context.library, gap = gap)) }
                ranking.songs.filter(fit).take(DRAW_FROM).ifEmpty { ranking.others.filter(fit).take(count) }.ifEmpty { null }
            } ?: break
            val best = top.first().score
            val weights = top.map { exp(sure * SHARP * (it.score - best)) }
            val at = drawn(weights, random)
            MoodPick(top[at].song, weights[at] / weights.sum(), explore = false, if (top[at] in ranking.songs) reasonOf(session, ranking.known, top[at]) else MoodReason(ReasonKind.NONE, null), side)
        }
        picks += pick
        songs += pick.song
        used += pick.song.path
    }
    return picks
}

/** The place drawn from [weights] (each likelier by its weight). */
private fun drawn(weights: List<Double>, random: Random): Int {
    var left = random.nextDouble() * weights.sum()
    weights.forEachIndexed { i, weight ->
        left -= weight
        if (left < 0) return i
    }
    return weights.lastIndex
}

/**
 * Why [picked] fits [session]: a new start after Change it up, else the one song [known] that gave it [CLEARLY] of its
 * score, else the songs kept when they did together.
 */
private fun reasonOf(session: MoodSession, known: List<String>, picked: MoodScored): MoodReason {
    if (session.changed) return MoodReason(ReasonKind.CHANGED, session.seed)
    val half = picked.pluses * CLEARLY
    val most = picked.alike.indices.maxByOrNull { picked.alike[it] }
    return when {
        most == null || picked.pluses <= 0 -> MoodReason(ReasonKind.NONE, null)
        picked.alike[most] >= half && (session.started || known[most] != session.seed) -> MoodReason(if (known[most] == session.seed) ReasonKind.STARTED else ReasonKind.KEPT, known[most])
        picked.alike.indices.sumOf { if (known[it] == session.seed) 0.0 else picked.alike[it] } >= half -> MoodReason(ReasonKind.KEPT_SONGS, null)
        else -> MoodReason(ReasonKind.NONE, null)
    }
}

/** The part of the day [hour] is in: 8 parts of 3 hours, from midnight. */
fun partOfDay(hour: Int): Int = hour / HOURS_PER_PART

/** The day in parts of [HOURS_PER_PART] hours. */
const val PARTS_OF_DAY: Int = 8
private const val HOURS_PER_PART = 3

/** A family of genres with fewer songs than this is too small to hold the mood to. */
private const val GENRE_POOL = 20

private const val FIT = 0.70
private const val TASTE = 0.10
private const val HOUR = 0.02
private const val AGAINST = 0.15
private const val LATELY = 0.05

/** The draw keeps to the best the more sure the session is: from 1 to 1 + [MAX_SURE] times [SHARP] per unit of score. */
private const val SHARP = 20.0
private const val SURE_STEP = 0.75
private const val MAX_SURE = 3.0
private const val DRAW_FROM = 40

/** Explorations come from these places down the ranking. */
private const val EXPLORE_FROM = 5
private const val EXPLORE_BAND = 30
