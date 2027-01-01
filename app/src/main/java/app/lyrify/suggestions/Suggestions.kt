package app.lyrify.suggestions

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.huddle.HuddleGraph
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.overnight.AiLyrics
import app.lyrify.player.CampPart
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerGraph
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.Repeat
import app.lyrify.player.ServicePart
import app.lyrify.player.ShuffleStep
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.onLiveCamp
import app.lyrify.player.partScope
import app.lyrify.settings.Adventure
import app.lyrify.settings.HeldSong
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.similar.SimilarGraph
import app.lyrify.sound.SoundAnalysis
import app.lyrify.sound.SoundPoint
import app.lyrify.stats.Fact
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.Look
import app.lyrify.stats.MoodOffer
import app.lyrify.stats.Offer
import app.lyrify.stats.OfferBatch
import app.lyrify.stats.PlayLogStore
import app.lyrify.stats.StartedBy
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.codeOf
import app.lyrify.stats.dayOf
import app.lyrify.stats.endsQuiet
import app.lyrify.stats.facts
import app.lyrify.stats.realMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.random.Random
import kotlinx.datetime.toJavaDayOfWeek
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate

// Suggestions for the whole app: the taste kept up to date from the play log (only the new plays read), the songs the
// user held out (Not now, Never), For you, Autoplay's and Smart shuffle's songs for the queue playing, More like
// this, Why this? and Suggestions health. The heavy work runs on its own dispatcher, never the main thread.

/** Not now holds a song out of suggestions this long (user, 2026-11-22). */
const val NOT_NOW_MS: Long = 30 * 86_400_000L

/** [song] held out of suggestions until [now] plus [NOT_NOW_MS]; a Not now that ran out leaves the list. */
fun SuggestionSettings.notNow(song: SongRef, now: Long): SuggestionSettings =
    copy(notNow = notNow.filter { it.at > now && it.song.path != song.path } + HeldSong(song, now + NOT_NOW_MS))

/** [song] never suggested from [now] on, till it is allowed again; it leaves Not now. */
fun SuggestionSettings.never(song: SongRef, now: Long): SuggestionSettings =
    copy(never = never.filter { it.song.path != song.path } + HeldSong(song, now), notNow = notNow.filter { it.song.path != song.path })

/** [song] back in suggestions, from Never or Not now. */
fun SuggestionSettings.allow(song: SongRef): SuggestionSettings =
    copy(never = never.filter { it.song.path != song.path }, notNow = notNow.filter { it.song.path != song.path })

/** The paths in [library] of the songs held out at [now]: Never, and Not now till it runs out; a moved song found by its id. */
fun SuggestionSettings.heldPaths(now: Long, library: Library): Set<String> =
    (never + notNow.filter { it.at > now }).mapNotNullTo(HashSet()) { library.resolver.find(it.song)?.path }

/** Songs suggestions put into queue [queueId], each after the item with the uid it names, marked [by]. */
data class Feed(val queueId: String, val by: Suggested, val songs: List<Pair<Long, SongRef>>, val batch: OfferBatch)

/** The reason as it is kept with its list or queue. */
fun Reason.kept(): JsonElement = json.encodeToJsonElement(Reason.serializer(), this)

/** The reason [kept]; null for none, and for one another version of KJB wrote that this one does not know. */
fun reasonIn(kept: JsonElement?): Reason? = kept?.let {
    try {
        json.decodeFromJsonElement(Reason.serializer(), it)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private val json: Json = Json { ignoreUnknownKeys = true }

/** A list on its page waits this long for what the plays say of its songs. */
internal const val FACTS_WAIT_MS: Long = 300

/** Suggestions health and when it was worked out (wall-clock millis). */
data class HealthNow(val health: Health, val at: Long)

/** For you's [picks], when their list was made (wall-clock millis; null for one of 4.7.0) and the [day] it is for. */
data class ForYou(val picks: List<Pick>, val at: Long? = null, val day: LocalDate? = null) : List<Pick> by picks

/** The weekly mix (KJB 4.2) as it stands this week: none yet, or made. */
sealed interface WeeklyMix {
    /** When the next mix is made: the next mix day. */
    val next: LocalDate

    /** No mix yet: [plays] counted so far of the [WEEKLY_FIRST_PLAYS] the first one needs ahead of its day, [next]. */
    data class Waiting(val plays: Int, override val next: LocalDate) : WeeklyMix

    /**
     * The mix [made] on the mix day, its songs with their reasons ([picks], those held out since left out), [quiet] when
     * the week before it had few plays, and how many of its songs were [played] since it was made.
     */
    data class Made(val made: LocalDate, override val next: LocalDate, val quiet: Boolean, val picks: List<Pick>, val played: Int) : WeeklyMix
}

/**
 * Suggestions over [log], [library] (null while it is read), the favourite songs with the date each became one
 * ([favourites]; 0 unknown) and the user's [settings]; For you's last lists kept in [forYouFile], this week's mix in
 * [weeklyFile] and why each song came into a queue in [queueReasonsFile] (none in tests: memory only).
 * The other sources ([interactions], [similar], [friends]) add small boosts and give nothing when missing or failing.
 * [factsOf]: what the plays read say of the songs at these paths; no pick depends on it ([withFacts]).
 * Keep this mood also reads the [playlists] (each one's songs, by its id), the script of a song's [lyrics] when known, and
 * each song's [sound] from the sound analysis (by path; none until it has run). Autoplay and Smart shuffle read the playlists and the sound too, and
 * [soundSays] hears each time it was worked out whether it has a say there, and by how many pairs of songs; while nothing is
 * analysed, only that it is so no longer.
 *
 * The plays are read whole once a day and after many were written at once ([changed]), and otherwise only from a while
 * before the latest one, or before they were last read when that one is dated ahead, so a play still going, written again as
 * it closes, is read as it is now. The taste is built again at once when the library or Favourites changed, and every few
 * minutes as recency fades. New plays wait until it is a minute old, but not for a new For you, Autoplay and Suggestions
 * health, nor where a read of them all brought other plays; a list already made needs only the plays.
 */
@Suppress("LongParameterList", "TooManyFunctions")
class Suggestions(
    private val log: PlayLogStore,
    private val library: () -> Library?,
    private val favourites: suspend () -> Map<SongRef, Long>,
    private val settings: SettingsStore,
    private val forYouFile: File?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val random: Random = Random.Default,
    private val interactions: InteractionSource = NoInteractions,
    private val similar: SimilarArtistSource = NoSimilarArtists,
    private val friends: FriendsSource = NoFriends,
    private val warn: (String) -> Unit = {},
    private val playlists: suspend () -> Map<String, List<SongRef>> = { emptyMap() },
    private val lyrics: (Song) -> Script? = { null },
    private val sound: suspend () -> Map<String, SoundPoint> = { emptyMap() },
    private val soundSays: (speaks: Boolean, pairs: Int) -> Unit = { _, _ -> },
    private val weeklyFile: File? = null,
    private val queueReasonsFile: File? = null,
    private val factsOf: suspend (plays: List<LoggedPlay>, library: Library, zone: ZoneId, now: Long, of: Set<String>) -> Map<String, List<Fact>> = ::facts,
    private val factsWaitMs: Long = FACTS_WAIT_MS,
) {
    private val lock = Mutex()
    private var plays: List<LoggedPlay> = emptyList()
    private var wholeAt: Long? = null

    /** When the log was last read, whole or in part. */
    private var readAt = 0L

    /** How often many plays were written at once, and how many of those times [plays] knows. */
    private val manyWritten = AtomicInteger()
    private var manyRead = 0
    private var playsChanged = false

    /** Whether the log could not be read at the last ask: [plays] are those of before. */
    private var behind = false
    private var built: Taste? = null
    private var builtFrom: Pair<Library, Map<String, Long>>? = null
    private var today: KeptMix? = null
    private var thisWeek: KeptMix? = null
    private var queueReasons: KeptReasons? = null
    private var checked: HealthNow? = null
    private val alike = HashMap<Boolean, Pair<Taste, Likeness>>()
    private var closeBySound: CloseBySound? = null

    /**
     * As [app.lyrify.stats.PlayStats.changed]: many plays written at once (null: an import, its Undo, a restore) may be old
     * ones, so the next ask reads the log whole. Nothing is read before, and the lists made stay.
     */
    fun changed(startedAt: Long?) {
        if (startedAt == null) manyWritten.incrementAndGet()
    }

    /** The taste now; null while the library is read or the play log was never read. */
    suspend fun taste(): Taste? = withContext(compute) { lock.withLock { current()?.second } }

    /** What the user held out of suggestions, as the settings have it now. */
    private suspend fun held(): SuggestionSettings = settings.settings.first().suggestions

    /**
     * The library and the taste now, the taste built again when it is due (see the class), or whenever the plays changed
     * when it must hold [exactly] the plays read (Suggestions health replays the plays against it, and neither a new For you
     * nor Autoplay brings back a song skipped a moment ago).
     */
    private suspend fun current(exactly: Boolean = false): Pair<Library, Taste>? = read()?.let { it to tasteTo(it, exactly) }

    /** The library now, the plays read; null while the library is read or the play log was never read. */
    private suspend fun read(): Library? = library()?.takeIf { read(clock()) }

    private suspend fun tasteTo(library: Library, exactly: Boolean = false): Taste {
        val now = clock()
        val liked = favourites().mapNotNull { (ref, at) -> library.resolver.find(ref)?.let { it.path to at } }.toMap()
        val old = built
        val same = builtFrom?.let { it.first === library && it.second == liked } == true
        if (old != null && same && old.now <= now && now - old.now < STALE_MS && (!playsChanged || (!exactly && now - old.now < REBUILD_MS))) return old
        val taste = Taste.of(
            plays, library, liked, now, zone(),
            interactions = quietly { interactions.since(now - INTEREST_MS) }.orEmpty(),
            friendPlays = quietly { friends.since(now - FRIENDS_MS) }.orEmpty(),
            similar = quietly { similar.similar(library.artists.map { it.name }) }.orEmpty(),
        )
        built = taste
        builtFrom = library to liked
        playsChanged = false
        return taste
    }

    /** The play log into [plays] ([Suggestions]); false while it was never read. */
    private suspend fun read(now: Long): Boolean {
        val written = manyWritten.get()
        if (written != manyRead || wholeAt?.let { now - it in 0 until WHOLE_EVERY_MS } != true) {
            val all = quietly { log.all() }.also { behind = it == null } ?: return wholeAt != null
            // Old plays among them can change it all, and a Weekly mix made from the taste before stays for a week.
            if (all != plays) built = null
            plays = all
            wholeAt = now
            readAt = now
            manyRead = written
            return true
        }
        val from = minOf(plays.lastOrNull()?.startedAt ?: now, now, readAt) - REREAD_MS
        val fresh = quietly { log.since(from) }.also { behind = it == null } ?: return true
        readAt = now
        val kept = plays.indexOfFirst { it.startedAt >= from }.let { if (it < 0) plays.size else it }
        if (plays.subList(kept, plays.size) != fresh) {
            plays = plays.subList(0, kept) + fresh
            playsChanged = true
        }
        return true
    }

    /** [read]'s answer, or null when it failed: a source that fails gives nothing, and suggestions go on. */
    private suspend fun <T> quietly(read: suspend () -> T?): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        warn("suggestions: a source not read (${e.javaClass.simpleName})")
        null
    }

    /**
     * For you: made when it is looked at and kept until the phone's day turns, its mix is changed in Settings, or
     * [FOR_YOU_SONGS] songs were heard or skipped since. For those songs alone it waits while it [stays], and at the first
     * look after KJB starts. The [newest] is the list made last, whatever came since. Songs held out since leave it at once.
     * Each song with the reason it came for when the list was made, which stays as said but for three a play can make
     * untrue ([stillTrue]). A look only: what shows a list keeps to that one by [stillForYou].
     */
    suspend fun forYou(stays: Boolean = false, newest: Boolean = false): ForYou = withContext(compute) {
        lock.withLock {
            val library = read() ?: return@withLock ForYou(emptyList())
            val zone = zone()
            val now = clock()
            val settings = held()
            val held = settings.heldPaths(now, library)
            val day = dayOf(now, zone).date.toString()
            val kept = today?.takeIf { newest || it.day == day } ?: loadMix(forYouFile, day, library, zone)
            val anew = !newest && kept?.at != null && (kept.by != settings.adventure || (today != null && !stays && !kept.few && playedSince(kept.at, now, library) >= FOR_YOU_SONGS))
            val mix = kept?.takeUnless { anew } ?: run {
                // With the play of a moment ago too: a song just skipped doesn't come back.
                val taste = tasteTo(library, exactly = true)
                val picks = forYou(taste, library, startOf(settings.adventure), leftOut(taste, library, held, FOR_YOU_SONGS), random, zone, shown = shown(library, now, zone))
                val before = (today ?: load(forYouFile, KeptMix.serializer()))?.let { listOf(it.copy(before = emptyList())) + it.before }.orEmpty().take(LISTS_BEFORE)
                (kept?.takeIf { picks.size < LEAST_ANEW }?.copy(by = settings.adventure, few = true) ?: KeptMix(day, picks.map(::stored), said = true, at = now, by = settings.adventure, before = before))
                    .also { save(forYouFile, KeptMix.serializer(), it) }
            }
            today = mix
            ForYou(picksOf(mix, library, held), mix.at, LocalDate.parse(mix.day))
        }
    }

    /**
     * The For you on screen, [shown], as it stands now: the same list, whichever was made since, without the songs gone or
     * held out, each line as it is still true ([stillTrue]). Makes none and changes nothing. A list no longer kept
     * ([LISTS_BEFORE]) goes by what is shown of it.
     */
    suspend fun stillForYou(shown: ForYou): ForYou = withContext(compute) {
        lock.withLock {
            val library = read() ?: return@withLock shown
            val mix = today?.madeAt(shown.at) ?: KeptMix(shown.day.toString(), shown.picks.map(::stored))
            shown.copy(picks = picksOf(mix, library, held().heldPaths(clock(), library)))
        }
    }

    /** The list made [at]: this one or one of those before it; null for none. */
    private fun KeptMix.madeAt(at: Long?): KeptMix? = (listOf(this) + before).firstOrNull { it.at == at }

    /**
     * This week's mix (KJB 4.2): made once on the mix day (Settings > Suggestions) and kept all week, whatever is played;
     * songs held out since leave it at once, each song with its reason as For you has it. None yet while fewer
     * than [WEEKLY_FIRST_PLAYS] plays counted before that day. After a quiet week (under [QUIET_WEEK_PLAYS] plays in the 7
     * days before it) it leans on the songs loved before, and played lately or not, they may come back. Null while the
     * library is read.
     */
    suspend fun weekly(): WeeklyMix? = withContext(compute) { lock.withLock { week() } }

    /**
     * [picks] of the [weekly] mix, or of the For you made [at], as the list's page shows them: up to [FACTS_MOST] songs with a
     * [Pick.fact], in place of a reason that gives way to it ([givesWay]). The first of the list that have one as its page
     * first shows are kept with it; once a song's is no longer true, no other song gets one. Null when the plays could
     * not be read or counted, or not in [factsWaitMs]: the list waits no longer, and nothing else does. [made]: the weekly
     * mix's day.
     */
    suspend fun withFacts(weekly: Boolean, picks: List<Pick>, at: Long? = null, made: LocalDate? = null): List<Pick>? = withContext(compute) {
        // Of its own: counting can't be stopped, and the wait would last as long.
        val asked = CoroutineScope(compute).async {
            val (library, plays) = lock.withLock { read()?.takeIf { !behind }?.let { it to plays } } ?: return@async null
            factsOf(plays, library, zone(), clock(), picks.mapTo(HashSet()) { it.song.path })
        }
        quietly { withTimeoutOrNull(factsWaitMs) { asked.await()?.let { chosen(weekly, picks, at, made, it) } } }
    }

    /**
     * [picks] for a page to [show], [withFacts]; null [shown]: it has none of this list yet, as one opened, or drawn anew when
     * the phone turned. One on screen is shown at once with the facts it had, so a song held out leaves without waiting, and
     * stays so where they can't be counted now: a number until its song is heard (its page asks as that play ends, not as it
     * counts), the song it is played after in any case. Those words stay true, though two early skips, or other songs picked
     * after that one, end the line at the next count. Counted anew, a line stays or goes for good: no other song gets one,
     * and none is said after another song.
     */
    suspend fun showWithFacts(weekly: Boolean, picks: List<Pick>, at: Long? = null, made: LocalDate? = null, shown: List<Pick>?, show: (List<Pick>) -> Unit) {
        val had = shown.orEmpty().mapNotNull { pick -> pick.fact?.let { pick.song.path to it } }.toMap()
        val stands = if (had.isEmpty()) picks else withContext(compute) {
            lock.withLock {
                val library = library() ?: return@withLock picks
                picks.map { pick -> pick.copy(fact = had[pick.song.path]?.takeIf { it !is Fact.Times || stillTrue(listOf(pick.song to Reason.NotSince(it.lastAt).kept()), library, going = true).single() != null }) }
            }
        }
        if (shown != null) show(stands)
        if (shown != null && stands.none { it.fact != null }) return
        val counted = withFacts(weekly, picks, at, made) ?: stands
        show(if (shown == null) counted else counted.zip(stands) { now, stood -> now.copy(fact = now.fact?.takeIf { if (it is Fact.After) it.song == (stood.fact as? Fact.After)?.song else stood.fact is Fact.Times }) })
    }

    /** [withFacts], from all that was [found]. */
    private suspend fun chosen(weekly: Boolean, picks: List<Pick>, at: Long?, made: LocalDate?, found: Map<String, List<Fact>>): List<Pick> = lock.withLock {
        val library = library() ?: return@withLock picks
        val last = if (weekly) thisWeek?.takeIf { it.day == made.toString() } else today
        val mix = last?.madeAt(at)?.takeIf { it.facts || it === last } ?: return@withLock picks
        val kept = if (mix.facts) mix else {
            val first = picks.mapNotNull { pick -> found[pick.song.path]?.firstOrNull()?.takeIf { givesWay(pick.reason, it) }?.let { pick.song.path to (it is Fact.Times) } }.take(FACTS_MOST).toMap()
            mix.copy(songs = mix.songs.map { it.copy(times = first[library.resolver.find(SongRef(it.path, it.id))?.path]) }, facts = true).also {
                if (weekly) thisWeek = it else today = it
                save(if (weekly) weeklyFile else forYouFile, KeptMix.serializer(), it)
            }
        }
        val times = kept.songs.filter { it.times != null }.associate { library.resolver.find(SongRef(it.path, it.id))?.path to it.times }
        picks.map { pick -> pick.copy(fact = found[pick.song.path]?.firstOrNull { (it is Fact.Times) == times[pick.song.path] }) }
    }

    /** Whether [reason] gives its row to [fact]: never one that says why the song came. */
    private fun givesWay(reason: Reason?, fact: Fact): Boolean = when (reason) {
        null, is Reason.NotSince -> true
        is Reason.NewFrom, is Reason.MoreFrom, is Reason.LikedGenre, is Reason.Picked, is Reason.Played -> fact is Fact.After
        is Reason.Follows, is Reason.Together, is Reason.LikeArtist, is Reason.LikeQueue, is Reason.SameArtistAs, is Reason.SameGenreAs, is Reason.SoundsLike,
        is Reason.Friends, Reason.HeardToEnd, Reason.Favourite, is Reason.SameArtist, is Reason.SameGenre, Reason.SameYears -> false
    }

    /** On how many of the last [SHOWN_DAYS] days each song stood in a list somebody looked at, by its path: only days after its last play. */
    private suspend fun shown(library: Library, now: Long, zone: ZoneId): Map<String, Int> {
        val until = dayOf(now, zone).date
        val from = until.minusDays(SHOWN_DAYS - 1)
        // A clock set back leaves looks dated later than now.
        val days = quietly { log.looks(from.toKotlinLocalDate()) }.orEmpty().filter { it.day <= until.toKotlinLocalDate() }
            .flatMap { look -> look.songs.mapNotNull { library.resolver.find(SongRef(it)) }.map { it.path to look.day } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, days) -> days.toSet() }
        if (days.isEmpty()) return emptyMap()
        val start = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val played = plays.takeLastWhile { it.startedAt >= start }.filter { it.startedAt <= now && !othersChose(it) }
            .groupingBy { library.resolver.find(it.song)?.path }.fold(start) { last, play -> max(last, play.startedAt) }
        return days.mapValues { (path, on) -> on.count { day -> played[path]?.let { it < day.toJavaLocalDate().atStartOfDay(zone).toInstant().toEpochMilli() } != false } }
            .filterValues { it > 0 }
    }

    /** Notes that somebody looked at the [weekly] mix or For you with [picks] shown. */
    suspend fun looked(weekly: Boolean, picks: List<Pick>) {
        if (picks.isNotEmpty()) log.looked(Look(dayOf(clock(), zone()).date.toKotlinLocalDate(), if (weekly) "weekly_mix" else "for_you", picks.mapTo(LinkedHashSet()) { it.song.path }))
    }

    /**
     * "Your weekly mix is ready": this week's mix handed to [tell] once it is made, then marked told (also for another
     * run of KJB); null before it is made or once told. Its day missed (the phone off, say), it is told later in its
     * week; a [tell] that fails leaves it untold, for the next try.
     */
    suspend fun weeklyNews(tell: (WeeklyMix.Made) -> Unit): WeeklyMix.Made? = withContext(compute) {
        lock.withLock {
            val mix = week() as? WeeklyMix.Made ?: return@withLock null
            val kept = thisWeek?.takeIf { !it.told } ?: return@withLock null
            tell(mix)
            thisWeek = kept.copy(told = true).also { save(weeklyFile, KeptMix.serializer(), it) }
            mix
        }
    }

    /** The plays since [at] that counted, were heard through or skipped early; one others chose, one still going and one dated ahead are none. */
    private fun playedSince(at: Long, now: Long, library: Library): Int = plays.takeLastWhile { it.startedAt >= at }.count { play ->
        val durationMs = library.resolver.find(play.song)?.durationMs ?: 0L
        play.startedAt <= now && play.end != null && (play.counted || heardToEnd(play, durationMs) || earlySkip(play, durationMs)) && !othersChose(play)
    }

    /**
     * Why the song at [path] in the library is in the [weekly] mix made last, or in the For you made [at], the last or one
     * of the [LISTS_BEFORE] before it, whatever day it is now: read as kept, never made here. Null when nothing says.
     */
    suspend fun keptReason(weekly: Boolean, path: String, at: Long?): Reason? = withContext(compute) {
        lock.withLock {
            val library = read() ?: return@withLock null
            val last = (if (weekly) thisWeek else today) ?: load(if (weekly) weeklyFile else forYouFile, KeptMix.serializer())
            val mix = last?.madeAt(at)
            val song = library.resolver.find(SongRef(path)) ?: return@withLock null
            stillTrue(listOf(song to mix?.songs?.firstOrNull { library.resolver.find(SongRef(it.path, it.id))?.path == path }?.why), library).single()
        }
    }

    /**
     * Whether the Weekly mix [queue] plays left out the songs just heard, as one made after a quiet week does not: read as
     * kept, never made here. False when it is not the one kept, by its songs and by when the queue was made.
     */
    suspend fun weeklyLeavesOutHeard(queue: Queue): Boolean = withContext(compute) {
        lock.withLock {
            val mix = thisWeek ?: load(weeklyFile, KeptMix.serializer())
            mix?.quiet == false && mix.day <= dayOf(queue.startedAt, zone()).date.toString() &&
                queue.items.all { item -> item.sourceIndex == null || mix.songs.any { it.path == item.song.path } }
        }
    }

    /** [weekly] under the lock. */
    private suspend fun week(): WeeklyMix? {
        val library = read() ?: return null
        val zone = zone()
        val now = clock()
        val settings = held()
        val held = settings.heldPaths(now, library)
        val made = dayOf(now, zone).date.with(TemporalAdjusters.previousOrSame(settings.weeklyDay.toJavaDayOfWeek()))
        val start = made.atStartOfDay(zone).toInstant().toEpochMilli()
        val mix = thisWeek?.takeIf { it.day == made.toString() } ?: loadMix(weeklyFile, made.toString(), library, zone) ?: run {
            if (plays.count { it.counted && it.startedAt < start } < WEEKLY_FIRST_PLAYS) return WeeklyMix.Waiting(plays.count { it.counted }, made.plusWeeks(1))
            val weekBefore = made.minusWeeks(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val quiet = plays.count { it.counted && it.startedAt in weekBefore until start } < QUIET_WEEK_PLAYS
            val taste = tasteTo(library)
            val usual = startOf(settings.adventure)
            // About half to rediscover or new (For you has about a third); after a quiet week, mostly songs loved before.
            val share = if (quiet) Mix(QUIET_EXPLORE, QUIET_DISCOVER) else usual.copy(explore = max(usual.explore, WEEKLY_EXPLORE))
            val picks = forYou(taste, library, share, if (quiet) held else leftOut(taste, library, held, WEEKLY_SONGS), random, zone, WEEKLY_SONGS, shown(library, now, zone))
            KeptMix(made.toString(), picks.map(::stored), quiet, said = true).also { save(weeklyFile, KeptMix.serializer(), it) }
        }
        thisWeek = mix
        val picks = picksOf(mix, library, held)
        // From the plays just read, not the taste, which may be a minute behind them.
        val since = plays.filter { it.counted && it.startedAt >= start }.mapNotNullTo(HashSet()) { library.resolver.find(it.song)?.path }
        val played = picks.count { it.song.path in since }
        return WeeklyMix.Made(made, made.plusWeeks(1), mix.quiet, picks, played)
    }

    /** [mix]'s songs still in [library]'s music and not [held] out, each with its reason. */
    private fun picksOf(mix: KeptMix, library: Library, held: Set<String>): List<Pick> {
        val songs = mix.songs.mapNotNull { stored -> library.resolver.find(SongRef(stored.path, stored.id))?.takeIf { music(library, it) && it.path !in held }?.let { it to stored } }
        return songs.zip(stillTrue(songs.map { (song, stored) -> song to stored.why }, library)) { (song, stored), reason -> Pick(song, stored.bucket, reason) }
    }

    /**
     * Each song's reason in [kept], as it was when the song was suggested. Only two are taken back, once a play made them
     * untrue: "Not played since March" and "You hear it to the end every time"; and "New from Kestrel" is "More from
     * Kestrel" after any play. Told by the plays just read, not the taste, which may be a minute behind them; a play still
     * going (one that began in KJB and has no end) takes nothing back, but with [going] the date once it counts, as its
     * number in Song info is then another.
     */
    private fun stillTrue(kept: List<Pair<Song, JsonElement?>>, library: Library, going: Boolean = false): List<Reason?> {
        val reasons = kept.map { (song, why) -> song to reasonIn(why) }
        val told = reasons.filter { (_, reason) -> reason is Reason.NotSince || reason == Reason.HeardToEnd || reason is Reason.NewFrom }.map { (song) -> song }
        val paths = told.mapTo(HashSet()) { it.path }
        val ids = told.mapNotNullTo(HashSet()) { it.ref.mediaStoreId }
        // One walk for all the songs, as each play logged asks again. The resolver finds a play's song by its path, or else
        // its id, or not at all: only a play with one of the ids at another path has to ask it.
        val heard = if (told.isEmpty()) emptyMap() else plays.filter { it.song.path in paths || it.song.mediaStoreId in ids }
            .groupBy { play -> play.song.path.takeIf { it in paths } ?: library.resolver.find(play.song)?.path }
        return reasons.map { (song, reason) ->
            val mine = heard[song.path].orEmpty()
            when (reason) {
                is Reason.NotSince -> reason.takeIf { mine.none { it.startedAt > reason.lastPlayedAt && (it.end != null || it.start == null || (going && it.counted)) && endsQuiet(it, song.durationMs) } }
                Reason.HeardToEnd -> reason.takeIf { everyTime(mine.count { heardToEnd(it, song.durationMs) }, mine.count { earlySkip(it, song.durationMs) }, mine.count { it.end != null }) }
                is Reason.NewFrom -> if (mine.none { it.end != null || it.start == null }) reason else Reason.MoreFrom(reason.artist)
                else -> reason
            }
        }
    }

    /**
     * The mix for [day] kept in [file]; null for none. One a KJB made that kept no reasons (4.7.0) gets them once, by the
     * taste now, and keeps them.
     */
    private suspend fun loadMix(file: File?, day: String, library: Library, zone: ZoneId): KeptMix? {
        val mix = load(file, KeptMix.serializer())?.takeIf { it.day == day } ?: return null
        if (mix.said) return mix
        val taste = tasteTo(library)
        val songs = mix.songs.map { stored -> stored.copy(why = library.resolver.find(SongRef(stored.path, stored.id))?.let { reasonNow(it, stored.bucket, taste, library, zone) }?.kept()) }
        return mix.copy(songs = songs, said = true).also { save(file, KeptMix.serializer(), it) }
    }

    private fun stored(pick: Pick): StoredPick = StoredPick(pick.song.ref.path, pick.song.ref.mediaStoreId, pick.bucket, pick.reason?.kept())

    private fun <T> load(file: File?, serializer: KSerializer<T>): T? {
        val kept = file?.takeIf { it.isFile } ?: return null
        return try {
            json.decodeFromString(serializer, kept.readText())
        } catch (e: IOException) {
            warn("suggestions: ${file.name} not read (${e.javaClass.simpleName})")
            null
        } catch (e: SerializationException) {
            warn("suggestions: ${file.name} unreadable (${e.javaClass.simpleName})")
            null
        }
    }

    /** Written aside, then moved over [file]; a failure keeps [value] in memory for this run. */
    private fun <T> save(file: File?, serializer: KSerializer<T>, value: T) {
        if (file == null) return
        val aside = File(file.path + TMP)
        try {
            file.parentFile?.mkdirs()
            aside.writeText(json.encodeToString(serializer, value))
            Files.move(aside.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            aside.delete()
            warn("suggestions: ${file.name} not written (${e.javaClass.simpleName})")
        }
    }

    /**
     * Why each of [picks] came into [queue], kept for Up next and Why this?; written only when it says something new. A song
     * that left the queue keeps its reason for an Undo, but is the first to go once there are [REASONS_KEPT].
     */
    private suspend fun keep(queue: Queue, library: Library, picks: List<Pick>) = lock.withLock {
        val before = queueReasons()
        val paths = picks.mapTo(HashSet()) { it.song.path }
        val inQueue = queue.items.mapTo(HashSet()) { it.song.path }
        val others = before.queues.firstOrNull { it.id == queue.id }?.songs.orEmpty()
            .map { it to (library.resolver.find(SongRef(it.path, it.id))?.path ?: it.path) }
            .filter { (_, path) -> path !in paths }
            .sortedBy { (_, path) -> path in inQueue }
            .map { (kept) -> kept }
        val songs = (others + picks.mapNotNull { pick -> pick.reason?.let { QueueReason(pick.song.ref.path, pick.song.ref.mediaStoreId, it.kept()) } }).takeLast(REASONS_KEPT)
        val after = KeptReasons((before.queues.filter { it.id != queue.id } + QueueReasons(queue.id, songs)).filter { it.songs.isNotEmpty() }.takeLast(QUEUES_KEPT))
        if (after == before) return@withLock
        queueReasons = after
        save(queueReasonsFile, KeptReasons.serializer(), after)
    }

    private fun queueReasons(): KeptReasons = queueReasons ?: (load(queueReasonsFile, KeptReasons.serializer()) ?: KeptReasons()).also { queueReasons = it }

    /**
     * Why a suggestion put the song at [path] in the library into queue [queueId]; null when nothing stood out, it is no longer
     * known, or the plays can't be read, which may have made it untrue. What it has in common with another song is told by both
     * songs' tags and sounds as they are now.
     */
    suspend fun queueReason(queueId: String, path: String): Reason? = withContext(compute) {
        lock.withLock {
            val songs = queueReasons().queues.firstOrNull { it.id == queueId }?.songs ?: return@withLock null
            val (library, taste) = current() ?: return@withLock null
            val song = library.resolver.find(SongRef(path)) ?: return@withLock null
            // The latest: a song that moved and came again is there under both its paths.
            val reason = stillTrue(listOf(song to songs.lastOrNull { library.resolver.find(SongRef(it.path, it.id))?.path == path }?.why), library).single()
            val led = ((reason as? Reason.SameArtistAs)?.song ?: (reason as? Reason.SameGenreAs)?.song ?: (reason as? Reason.SoundsLike)?.song)?.let { library.resolver.find(SongRef(it)) }
                ?: return@withLock reason
            val likeness = likeness(library, taste)
            if (reason is Reason.SoundsLike) closeBy(led, song, likeness, bySound(library, likeness)) else inCommon(led, song, likeness)
        }
    }

    /**
     * What is close by sound to the songs that lead Autoplay and Smart shuffle, worked out when the library or the sounds
     * changed. Null while sound has no say or can't be read: no song comes by it then, and no line names it.
     */
    private suspend fun bySound(library: Library, likeness: Likeness): CloseBySound? {
        val points = quietly { sound() } ?: return null
        val before = closeBySound
        val now = before?.takeIf { it.library === library && it.points === points } ?: quietly { CloseBySound(library, points, likeness) }?.also {
            closeBySound = it
            // Nothing to say while nothing is analysed, but that it is so no longer.
            if (points.isNotEmpty() || before?.points?.isNotEmpty() == true) quietly { soundSays(it.speaks, it.pairs) }
        }
        return now?.takeIf { it.speaks }
    }

    /**
     * How alike songs are, for Keep this mood and what is close to the songs that lead, by [taste]: built again with each
     * taste, with the playlists and artist genres of then. Only for a [mood] are lyrics read: it may mean a file a song.
     */
    private suspend fun likeness(library: Library, taste: Taste, mood: Boolean = false): Likeness = alike[mood]?.takeIf { it.first === taste }?.second ?: run {
        val lists = quietly { playlists() }.orEmpty().mapValues { (_, refs) -> refs.mapNotNull { library.resolver.find(it)?.path } }
        val genres = quietly { similar.genres(library.artists.map { it.name }) }.orEmpty()
        Likeness(library, taste.follows, lists, taste.similar, genres, if (mood) lyrics else { _ -> null })
    }.also {
        alike.values.removeAll { (of) -> of !== taste }
        alike[mood] = taste to it
    }

    /**
     * What Keep this mood ranks with now for a session that leans on [lead]: none of [inQueue] (the queue's songs and those
     * the user took out of it), none held out;
     * with version B, how alike songs sound, once the analysis has that song.
     */
    private suspend fun moodContext(library: Library, taste: Taste, inQueue: Set<String>, lead: String): MoodContext {
        val likeness = likeness(library, taste, mood = true)
        val heard = quietly { sound() }.orEmpty().takeIf { lead in it }?.let { points -> SoundLikeness(likeness) { points[it.path] } }
        return MoodContext(library, likeness, taste, inQueue + held().heldPaths(clock(), library), clock(), zone(), heard)
    }

    /**
     * Keep this mood's [count] picks for [session] after [before] (the queue's songs up to them, the latest last), none of
     * [inQueue] (as in [moodContext]) and none held out, the first at [firstSlot] of the session; none while the library is read.
     */
    suspend fun moodPicks(session: MoodSession, before: List<SongRef>, inQueue: Set<String>, count: Int, firstSlot: Int): List<MoodPick> = withContext(compute) {
        lock.withLock {
            val (library, taste) = current() ?: return@withLock emptyList()
            val songs = before.takeLast(MOOD_BEFORE).mapNotNull { library.resolver.find(it) }
            moodPicks(session, moodContext(library, taste, inQueue, session.lead), songs, count, random, firstSlot)
        }
    }

    /**
     * What [play] tells a mood session that began at [since]: how it was heard, whether its song was played in the 7 days
     * before, and a seek back; null when it says nothing, or its song is none a mood may pick (hidden, a short clip, gone).
     */
    suspend fun moodEvent(play: LoggedPlay, since: Long): MoodEvent.Played? = withContext(compute) {
        lock.withLock {
            val (library, taste) = current() ?: return@withLock null
            val song = library.resolver.find(play.song)?.takeIf { music(library, it) } ?: return@withLock null
            val heard = heardOf(play, song.durationMs, taste.weights) ?: return@withLock null
            val lately = taste.songs[song.path]?.times?.any { it in (since - HEARD_LATELY_MS) until since } == true
            MoodEvent.Played(song.path, heard, lately, seekedBack(play))
        }
    }

    /** "More like the first song" for [session] with the song [playing]; null while the library is read, or with no song to start from. */
    fun firstSong(session: MoodSession, playing: String?): MoodSession? = library()?.let { session.firstSong(it, playing) }

    /**
     * "Change it up" for [session] with the song [playing], none of [inQueue] (as in [moodContext]); null while the library
     * is read, when the play log was never read, and with no song to start from or none left to change to.
     */
    suspend fun changeItUp(session: MoodSession, playing: String?, inQueue: Set<String>): MoodSession? = withContext(compute) {
        lock.withLock {
            val (library, taste) = current() ?: return@withLock null
            session.changeItUp(moodContext(library, taste, inQueue, session.lead), playing)
        }
    }

    /** Those of [songs] that may not come any more, by path: Never, Not now till it runs out, and what is no music of the library's now, as a hidden song; none while the library is read. */
    suspend fun turnedDown(songs: List<SongRef>): Set<String> = withContext(compute) {
        val library = library() ?: return@withContext emptySet()
        val held = held().heldPaths(clock(), library)
        songs.filter { ref -> library.resolver.find(ref)?.let { it.path in held || !music(library, it) } == true }.mapTo(HashSet()) { it.path }
    }

    /** "Never suggest this"; false when the settings could not be written. */
    suspend fun never(song: SongRef): Boolean = settings.update { it.copy(suggestions = it.suggestions.never(song, clock())) }

    /** "Not now": out of suggestions for 30 days. */
    suspend fun notNow(song: SongRef): Boolean = settings.update { it.copy(suggestions = it.suggestions.notNow(song, clock())) }

    /** "Allow again", and Undo after Never or Not now. */
    suspend fun allow(song: SongRef): Boolean = settings.update { it.copy(suggestions = it.suggestions.allow(song)) }

    /** Who leads now: the song the user has just [chosen], which the log may not hold yet, when it is music, then the log's own ([leading]). */
    private fun leadNow(library: Library, chosen: Song?): List<Leader> =
        (listOfNotNull(chosen?.let { library.resolver.find(it.ref) }?.takeIf { music(library, it) }?.let { Leader(it) }) + leading(plays, library, clock()).leaders).distinctBy { it.song.path }.take(LEAD_SONGS)

    /**
     * Autoplay's songs to play after [queue], none of [inQueue] (the queue's own and those the user took out of
     * it), none held out, none played lately while others are left ([leftOut]);
     * [chosen] is the song playing when the user just picked it, [by] the setting to pick by (none: the one of now).
     */
    suspend fun autoplay(queue: List<Song>, inQueue: Set<String>, chosen: Song? = null, by: Adventure? = null): List<Pick> = withContext(compute) {
        lock.withLock {
            val (library, taste) = current(exactly = true) ?: return@withLock emptyList()
            val settings = held()
            // By where they are in this library: a file may have moved since the queue's songs were found.
            val avoid = leftOut(taste, library, inQueue + queue.mapNotNull { library.resolver.find(it.ref)?.path } + settings.heldPaths(clock(), library), AUTOPLAY_SONGS, after = queue)
            val likeness = likeness(library, taste)
            val adventure = by ?: settings.adventure
            autoplay(taste, library, startOf(adventure), queue, avoid, random, zone(), lead = leadNow(library, chosen), close = closeShare(adventure), likeness = likeness, sounds = bySound(library, likeness))
        }
    }

    /**
     * What the log says leads now ([leading]), by the plays that began up to [upTo]; null while the library is read, or when
     * the log cannot be.
     */
    suspend fun lead(upTo: Long = Long.MAX_VALUE): Lead? = withContext(compute) {
        val library = library() ?: return@withContext null
        val now = clock()
        quietly { log.since(now - REREAD_MS) }?.let { plays -> leading(plays.filter { it.startedAt <= upTo }, library, now) }
    }

    /**
     * Whether the songs suggestions put after the one playing in [queue] no longer go with it: it is music the user [chose], by
     * its uid, and has stayed with for [LEADS_AFTER_MS], and more than [STRAY_PART] of them are not close to it, those the user
     * placed apart. Null while that can't be told, or none waits. Asked at each write of the log, so what costs comes last.
     */
    suspend fun strayed(queue: Queue, chose: Long?): Boolean? = withContext(compute) {
        val waiting = queue.suggestedAhead
        val playing = queue.current?.takeIf { it.uid == chose && waiting.isNotEmpty() } ?: return@withContext null
        lock.withLock {
            val library = read() ?: return@withLock null
            val song = library.resolver.find(playing.song) ?: return@withLock null
            val play = plays.lastOrNull { it.startedAt <= clock() } ?: return@withLock null
            if (play.end != null || play.heardMs < LEADS_AFTER_MS || library.resolver.find(play.song) != song) return@withLock null
            if (play.start?.suggested != null || !music(library, song)) return@withLock false
            val likeness = likeness(library, tasteTo(library))
            waiting.count { item -> library.resolver.find(item.song)?.let { likeness.close(song, it) } != true } > waiting.size * STRAY_PART
        }
    }

    /** More like this for [seed] from [bases], without the songs held out. */
    suspend fun moreLike(seed: Seed, bases: Set<Basis>): MoreLike = withContext(compute) {
        lock.withLock {
            val (library, taste) = current() ?: return@withLock MoreLike(emptyList(), emptyList(), null)
            moreLike(taste, library, seed, bases, held().heldPaths(clock(), library), zone())
        }
    }

    /**
     * What suggestions add to [queue] now: under Smart shuffle, suggestions among its songs to come; with Autoplay on
     * ([autoplay]) and Repeat off, once its last song plays ([ended]), Autoplay's songs after it. A book's queue gets none, and a
     * queue keeping a mood none either (Keep this mood picks its songs, [MoodKeeper]). None of the songs at [without], nor
     * of those the user took out of the queue. The song
     * playing leads at once when it is the one the user [chose], by its uid. Off the main thread, even for a queue of
     * thousands of songs. Why each came is kept first, so Up next has its line as the song comes in.
     */
    suspend fun feed(queue: Queue, repeat: Repeat, autoplay: Boolean, ended: Boolean = queue.index == queue.items.lastIndex, without: Set<String> = emptySet(), chose: Long? = null): List<Feed> = withContext(compute) feed@{
        if (queue.source.kind == SourceKind.BOOK || queue.items.isEmpty() || queue.mood != null) return@feed emptyList()
        val library = library() ?: return@feed emptyList()
        val inQueue = queue.notToSuggest + without
        val playing = queue.current?.let { library.resolver.find(it.song) }
        val chosen = playing?.takeIf { queue.current?.uid == chose }
        val out = ArrayList<Feed>()
        val put = ArrayList<Pick>()
        // Read once: a batch is kept under the setting its songs were picked by.
        val adventure = held().adventure
        val batch = { by: Suggested, picks: List<Pick> -> OfferBatch(clock(), by, codeOf(adventure), picks.map { Offer(it.song.path, codeOf(it.bucket), it.close) }) }
        if (queue.shuffleStep == ShuffleStep.SMART) {
            val upcoming = queue.items.drop(queue.index + 1).mapNotNull { item -> library.resolver.find(item.song)?.let { item to it } }
            val started = queue.source.key.takeIf { queue.source.kind == SourceKind.ALBUM }
            val inserts = smart(playing, upcoming.map { (item, song) -> Upcoming(song, item.suggested != null) }, inQueue, started, chosen, adventure)
            val after = { at: Int -> if (at < 0) queue.current?.uid else upcoming.getOrNull(at)?.first?.uid }
            val songs = inserts.mapNotNull { insert -> after(insert.after)?.let { it to insert.pick.song.ref } }
            if (songs.isNotEmpty()) out += Feed(queue.id, Suggested.SMART_SHUFFLE, songs, batch(Suggested.SMART_SHUFFLE, inserts.map { it.pick }))
            inserts.mapTo(put) { it.pick }
        }
        if (autoplay && repeat == Repeat.OFF && ended) {
            val last = queue.items.last().uid
            // Smart shuffle's songs go in with these: they count as in the queue, each in its place.
            val mixed = out.flatMap { it.songs }
            val songs = queue.items.flatMap { item -> listOf(item.song) + mixed.filter { it.first == item.uid }.map { it.second } }
            val picks = autoplay(songs.mapNotNull { library.resolver.find(it) }, inQueue + mixed.map { it.second.path }, chosen, adventure)
            if (picks.isNotEmpty()) out += Feed(queue.id, Suggested.AUTOPLAY, picks.map { last to it.song.ref }, batch(Suggested.AUTOPLAY, picks))
            put += picks
        }
        if (put.isNotEmpty()) keep(queue, library, put)
        out
    }

    /** [feed], whose songs [put] puts in: when they don't go in after all, the reasons are again as they were. Whether they went in. */
    suspend fun feed(queue: Queue, repeat: Repeat, autoplay: Boolean, ended: Boolean, without: Set<String>, chose: Long?, put: (List<Feed>) -> Boolean): Boolean {
        val before = withContext(compute) { lock.withLock { queueReasons() } }
        var went = false
        try {
            went = put(feed(queue, repeat, autoplay, ended, without, chose))
        } finally {
            if (!went) withContext(NonCancellable + compute) {
                lock.withLock {
                    if (queueReasons() == before) return@withLock
                    queueReasons = before
                    save(queueReasonsFile, KeptReasons.serializer(), before)
                }
            }
        }
        return went
    }

    /** Notes the songs of [feeds] that went into a queue, [before] and [after] they did, and those that made way for them. */
    suspend fun offered(feeds: List<Feed>, before: Queue, after: Queue): Boolean = withContext(compute) {
        val were = before.items.mapTo(HashSet()) { it.uid }
        val are = after.items.mapTo(HashSet()) { it.uid }
        val came = after.items.filter { it.uid !in were }.mapTo(HashSet()) { it.song.path }
        val batches = feeds.map { feed -> feed.batch.copy(offers = feed.batch.offers.filter { it.song in came }) }.filter { it.offers.isNotEmpty() }
        log.offered(after.id, batches, before.items.filter { it.uid !in are }.map { it.song.path })
    }

    private suspend fun smart(playing: Song?, upcoming: List<Upcoming>, inQueue: Set<String>, startedAlbum: String?, chosen: Song?, adventure: Adventure): List<Insert> = withContext(compute) {
        lock.withLock {
            val (library, taste) = current() ?: return@withLock emptyList()
            val avoid = inQueue + taste.recentPaths + held().heldPaths(clock(), library)
            val mix = startOf(adventure)
            // Asked at every song, mostly with every place taken.
            if (slots(mix, playing, upcoming).isEmpty()) return@withLock emptyList()
            val likeness = likeness(library, taste)
            smartInserts(taste, library, mix, playing, upcoming, avoid, random, zone(), startedAlbum, leadNow(library, chosen), closeShare(adventure), likeness, bySound(library, likeness))
        }
    }

    /** The mix chosen, for Why this? and Settings. */
    suspend fun mix(): Mix = startOf(held().adventure)

    /** Suggestions health, worked out again when [again] or never yet this run; null while the library is read. */
    suspend fun health(again: Boolean = false): HealthNow? = withContext(compute) {
        lock.withLock {
            checked?.takeUnless { again }?.let { return@withLock it }
            val (library, taste) = current(exactly = true) ?: return@withLock null
            HealthNow(health(plays, taste, library), clock()).also { checked = it }
        }
    }

    /**
     * For you or the weekly mix as kept: the day it is for (the weekly mix's: the day it was made), its songs by path with
     * their id hint, bucket and reason, whether it was made after a [quiet] week, whether its news was [told], and whether its
     * reasons were kept with it ([said]; 4.7.0 kept none). For For you alone: when it was made ([at]; 4.7.0 kept none), its
     * mix in Settings then ([by]), the lists [before] it, the newest first, and [few] when too little was left to make another today.
     * [facts]: its songs with a fact are chosen ([withFacts]).
     */
    @Serializable
    private data class KeptMix(
        val day: String,
        val songs: List<StoredPick>,
        val quiet: Boolean = false,
        val told: Boolean = false,
        val said: Boolean = false,
        val at: Long? = null,
        val by: Adventure? = null,
        val before: List<KeptMix> = emptyList(),
        val few: Boolean = false,
        val facts: Boolean = false,
    )

    /**
     * [why]: read on its own ([reasonIn]), so one this KJB does not know costs its line, never the list. [times]: whether
     * the song's fact is a [Fact.Times] (false: a [Fact.After]), null for none; what it says is counted anew each time.
     */
    @Serializable
    private data class StoredPick(val path: String, val id: Long? = null, val bucket: Bucket, val why: JsonElement? = null, val times: Boolean? = null)

    /** Why suggestions came into the latest queues, the latest last: in a file of its own, as the queues go whole into a backup. */
    @Serializable
    private data class KeptReasons(val queues: List<QueueReasons> = emptyList())

    @Serializable
    private data class QueueReasons(val id: String, val songs: List<QueueReason>)

    /** [id]: the song's id hint, by which it is found once its file moved. */
    @Serializable
    private data class QueueReason(val path: String, val id: Long? = null, val why: JsonElement)

    private companion object {
        /** The play log is read whole at least this often; in between only from [REREAD_MS] before the latest play, or before it was last read when that play is dated ahead. */
        const val WHOLE_EVERY_MS: Long = 24 * 3_600_000L
        const val REREAD_MS: Long = 6 * 3_600_000L

        /** The taste is built again at most this often for new plays, but where it must hold them all ([current]), and at least this often as recency fades. */
        const val REBUILD_MS: Long = 60_000
        const val STALE_MS: Long = 10 * 60_000L

        /** First guess: more than this part of the waiting suggestions not close to the song chosen, and they are picked again. */
        const val STRAY_PART: Double = 0.75

        const val TMP: String = ".tmp"

        /** A new For you shorter than this doesn't take the old one's place. */
        const val LEAST_ANEW: Int = 10

        /** A look at a list counts for its songs this many days: a first guess. */
        const val SHOWN_DAYS: Long = 14

        /** So many songs of a list have a fact at most. */
        const val FACTS_MOST: Int = 2

        /** The For you lists before the last whose reasons are kept, as their queues may still play. */
        const val LISTS_BEFORE: Int = 3

        /** Keep this mood looks at this many songs before its picks, for the artist and album rules. */
        const val MOOD_BEFORE: Int = 10

        /** The weekly mix's share of rediscoveries and new songs at least; after a quiet week, its own mix. */
        const val WEEKLY_EXPLORE: Double = 0.5
        const val QUIET_EXPLORE: Double = 0.6
        const val QUIET_DISCOVER: Double = 0.15

        /** A song played this long before a mood session began was heard lately: its early skip says less. */
        const val HEARD_LATELY_MS: Long = 7 * 86_400_000L

        /** The reasons kept for Up next: of this many queues, the latest this many songs of each. */
        const val QUEUES_KEPT: Int = 5
        const val REASONS_KEPT: Int = 60
    }
}

/** Suggestions' objects, built by hand, one per process. */
object SuggestionsGraph {
    // Holds the application's context only, as every graph object does.
    @SuppressLint("StaticFieldLeak")
    @Volatile
    private var suggestions: Suggestions? = null

    /** What is written to the play log, as it is ([Suggestions.changed]); nothing to tell before the first ask. */
    fun changed(startedAt: Long?) {
        suggestions?.changed(startedAt)
    }

    /**
     * The script of a song's lyrics, from the `.lrc` beside it (at most [LRC_MAX_BYTES]), read once per song and run: none
     * without one. Keep this mood's similarity asks it for the songs it ranks, off the main thread.
     */
    private fun lyricsScripts(): (Song) -> Script? {
        val read = ConcurrentHashMap<String, Optional<Script>>()
        return { song ->
            read.getOrPut(song.path) {
                val lrc = File(song.path.substringBeforeLast('.') + ".lrc")
                Optional.ofNullable(runCatching { lrc.takeIf { it.isFile && it.length() <= LRC_MAX_BYTES }?.readText()?.let(::scriptOf) }.getOrNull())
            }.orElse(null)
        }
    }

    private const val LRC_MAX_BYTES: Long = 262_144

    /**
     * Suggestions over `plays.db`, the library, Favourites and the settings; For you in app-private
     * `files/for-you.json`, this week's mix in `files/weekly-mix.json`, why songs came into the queues in
     * `files/queue-reasons.json`.
     */
    @Synchronized
    fun suggestions(context: Context): Suggestions = suggestions ?: run {
        val app = context.applicationContext
        val library = LibraryGraph.repository(app).state
        val playlists = LibraryGraph.playlists(app)
        Suggestions(
            log = StatsGraph.log(app),
            library = { (library.value as? LibraryState.Ready)?.library },
            favourites = { playlists.state.first().let { state -> state.favouriteSongs.associateWith { state.favouriteAdded[it.path] ?: 0L } } },
            settings = Lyrify.settings(app),
            forYouFile = File(app.filesDir, "for-you.json"),
            interactions = StatsGraph.interactions(app),
            similar = SimilarGraph.cache(app),
            friends = HuddleGraph.friends(app),
            warn = { Log.w(LOG_TAG, it) },
            playlists = { playlists.state.first().playlists.associate { it.id to it.songs } },
            lyrics = lyricsScripts(),
            sound = { SoundAnalysis.points(app) },
            soundSays = { speaks, pairs ->
                val runLog = AiLyrics.runLog(app)
                val said = "Suggestions by sound: ${if (speaks) "speaks" else "silent"}"
                Log.i(LOG_TAG, "$said, $pairs pairs")
                // Only news: the log is the AI's.
                if (runLog.tail(Int.MAX_VALUE).lastOrNull { "Suggestions by sound: " in it }?.contains(said) != true) runLog.append("$said, $pairs pairs")
            },
            weeklyFile = File(app.filesDir, "weekly-mix.json"),
            queueReasonsFile = File(app.filesDir, "queue-reasons.json"),
        )
    }.also { suggestions = it }
}

/** The songs suggestions put after the one playing, but for those the user placed. */
private val Queue.suggestedAhead: List<QueueItem>
    get() = items.drop(index + 1).filter { !it.placed && (it.suggested == Suggested.AUTOPLAY || it.suggested == Suggested.SMART_SHUFFLE) }

/**
 * Suggestions in the playback service: Autoplay's songs after the queue's end and Smart shuffle's among its songs, put in
 * as the queue playing, its song, its length, Shuffle, Repeat or Autoplay change; Autoplay's songs still to come leave
 * when Autoplay is turned off or Repeat on. Once a search (a run of early skips) has found a song, what still waits is
 * picked again, close to that song; so it is when Familiar, Mix or Discover is chosen, and once for a song the user chose
 * that most of what waits does not go with ([Suggestions.strayed]), unless it was all picked for that song. A queue KJB
 * starts on before the library is read gets its songs as music first plays, so the start does no picking, or, paused too,
 * at the first of those changes once the library is read.
 */
class SuggestionsPart : ServicePart {
    private var scope: CoroutineScope? = null

    /**
     * The uid of the song the user chose that all that waits was picked for, or was looked at for, while it plays: not looked
     * at for it again. The end of a search leaves what waits then too.
     */
    private var looked: Long? = null

    private data class Moment(val queue: String?, val uid: Long?, val size: Int, val step: ShuffleStep?, val repeat: Repeat, val autoplay: Boolean, val due: Due?)

    /** What waits is to be picked again: [queue] as it was then. Each its own, so one that comes during a picking counts. */
    private class Due(val queue: Queue)

    override fun start(service: PlaybackService, session: MediaLibraryService.MediaLibrarySession) {
        val scope = partScope().also { scope = it }
        val core = PlayerGraph.core(service)
        val suggestions = SuggestionsGraph.suggestions(service)
        val settings = Lyrify.settings(service).settings.map { it.suggestions }
        val autoplay = settings.map { it.autoplay }.distinctUntilChanged()
        val counter = StatsGraph.counter(service)
        val library = LibraryGraph.repository(service).state
        val playing = callbackFlow {
            val listener = object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) trySend(Unit)
                }
            }
            session.player.addListener(listener)
            awaitClose { session.player.removeListener(listener) }
        }
        val due = MutableStateFlow<Due?>(null)
        // One at a time and after the songs are in: neither they nor the next ones wait for the log.
        val notes = Channel<suspend () -> Unit>(Channel.UNLIMITED)
        scope.launch { for (note in notes) note() }
        val put = { feeds: List<Feed>, change: (QueueBook) -> QueueBook ->
            val before = core.book.value.current
            core.upkeep(change)
            val after = core.book.value.current
            if (before != null && after != null && before.id == after.id && before.items != after.items) notes.trySend { suggestions.offered(feeds, before, after) }
        }
        var searching = false
        scope.launch { core.book.collect { if (it.current?.current?.uid != looked) looked = null } }
        scope.launch {
            counter.closed.collectLatest { closed ->
                // However late this runs, the song after it does not end the search unseen.
                val lead = suggestions.lead(upTo = closed.startedAt) ?: return@collectLatest
                searching = lead.searching || (searching && lead.songs.isNotEmpty())
                if (!searching) return@collectLatest
                counter.written.first { suggestions.lead()?.songs?.isNotEmpty() == true }
                searching = false
                // What was all picked for the song found stays.
                core.book.value.current?.takeIf { it.current?.uid != looked }?.let { due.value = Due(it) }
            }
        }
        scope.launch {
            // A search picks again by itself, and so does what is asked for already.
            fun others() = searching || due.value != null || CampPart.liveCamp.value != null
            counter.written.collect {
                val queue = core.book.value.current ?: return@collect
                if (queue.current?.uid == looked || others()) return@collect
                val strayed = suggestions.strayed(queue, core.chosen) ?: return@collect
                // What waits changed meanwhile: looked at again as it is then.
                if (others() || core.book.value.current?.items != queue.items) return@collect
                looked = queue.current?.uid
                if (strayed) due.value = Due(queue)
            }
        }
        scope.launch { settings.map { it.adventure }.distinctUntilChanged().drop(1).collect { due.value = core.book.value.current?.let(::Due) } }
        scope.launch {
            combine(core.book, core.repeat, autoplay, due) { book, repeat, on, _ -> Triple(book.current, repeat, on) }
                .distinctUntilChangedBy { (queue, repeat, on) -> Moment(queue?.id, queue?.current?.uid, queue?.items?.size ?: 0, queue?.shuffleStep, repeat, on, due.value) }
                .collectLatest { (queue, repeat, on) ->
                    if (queue == null) return@collectLatest
                    val waiting = queue.items.drop(queue.index + 1).any { it.suggested == Suggested.AUTOPLAY }
                    if (waiting && (!on || repeat != Repeat.OFF)) {
                        core.upkeep { it.unsuggest(queue.id, Suggested.AUTOPLAY) }
                        return@collectLatest
                    }
                    if (library.value !is LibraryState.Ready) {
                        // Nothing plays before the library is read.
                        playing.first()
                        if (CampPart.liveCamp.value != null) return@collectLatest
                    }
                    val asked = due.value
                    // A live Camp's songs to come stay: everybody in it sees them.
                    if (asked != null && CampPart.liveCamp.value == null) {
                        again(core, suggestions, asked.queue, repeat, on, put)
                    } else {
                        // As it is now: its songs may have changed places since.
                        val now = core.book.value.current
                        val chose = core.chosen
                        val feeds = now?.let { suggestions.feed(it, repeat, on, chose = chose) }.orEmpty()
                        if (feeds.isNotEmpty()) {
                            // Before they go in: that has it forgotten again if another song plays by now.
                            if (now?.suggestedAhead.isNullOrEmpty()) looked = chose
                            put(feeds) { book -> feeds.fold(book) { fed, feed -> fed.suggest(feed.queueId, feed.songs, feed.by) } }
                        }
                    }
                    due.compareAndSet(asked, null)
                }
        }
    }

    /**
     * The suggestions still to come in the queue playing picked again, out and in as one change and only for new ones, so Up
     * next never runs empty: with new ones of one kind the other's go too. Those the user placed stay. When the user changed
     * the queue while the songs were picked, theirs stands: they are picked for the queue as it is then, none that left it
     * since [asked].
     */
    private suspend fun again(core: PlayerCore, suggestions: Suggestions, asked: Queue, repeat: Repeat, autoplay: Boolean, put: (List<Feed>, (QueueBook) -> QueueBook) -> Unit) {
        while (true) {
            val queue = core.book.value.current?.takeIf { it.id == asked.id } ?: return
            val gone = asked.items.map { it.song.path }.toSet() - queue.items.map { it.song.path }.toSet()
            val without = { book: QueueBook -> book.unsuggest(queue.id, Suggested.AUTOPLAY, evenPlaced = false).unsuggest(queue.id, Suggested.SMART_SHUFFLE, evenPlaced = false) }
            val left = without(core.book.value).queue(queue.id) ?: return
            val ended = left.index == left.items.lastIndex || queue.items.drop(queue.index + 1).any { it.suggested == Suggested.AUTOPLAY }
            val chose = core.chosen
            val went = suggestions.feed(left, repeat, autoplay, ended, without = gone, chose = chose) { feeds ->
                var same = false
                put(feeds) { book ->
                    same = book.current?.copy(positionMs = queue.positionMs, updatedAt = queue.updatedAt) == queue
                    // Both kinds out before any comes in: each may draw a song that waited as the other's.
                    if (same && feeds.isNotEmpty()) feeds.fold(without(book)) { fed, feed -> fed.suggest(feed.queueId, feed.songs, feed.by) } else book
                }
                if (same && feeds.isNotEmpty()) looked = chose
                same
            }
            if (went) return
        }
    }

    override fun stop() {
        scope?.cancel()
        scope = null
    }
}

/** Keep this mood's recovery chips on the player: "More like the first song", "Change it up". */
enum class MoodChip { FIRST_SONG, CHANGE_IT_UP }

/** What the player shows of the mood kept in queue [queueId]: each of its songs' reason, by path, and whether the chips show. */
data class MoodNow(val queueId: String, val reasons: Map<String, MoodReason>, val chips: Boolean)

/** A change to the queues, made on the main thread ([app.lyrify.player.PlayerCore.change]). */
typealias QueueChange = (QueueBook) -> QueueBook

/**
 * Keep this mood as it runs, for the queue playing that keeps one ([follow]): its session from the queue's seed, and
 * [AHEAD] of its songs after the song playing, picked again after each play that closes ([heard], the next song staying but
 * for the first song kept after a run of early skips, and one turned down),
 * a recovery chip ([chip]), and a Not now, Never or favourite ([told]). [REST_MS] or more without music since the play before, also
 * inside a song, rests the session ([MoodSession.rested]). Each song offered goes to the impression log ([log]) with its chance and the similarity it
 * came from (metadata or sound, which take turns from a side drawn with [random] per session, item 136), and its outcome
 * once known: how it was heard, Not now or Never, or "replaced" when it was picked again before it played. Each call
 * gives the change to make to the queues, or null; one call at a time. Logs nothing of its own.
 */
class MoodKeeper(private val suggestions: Suggestions, private val log: PlayLogStore, private val clock: () -> Long, private val random: Random = Random.Default) {
    /** The session in queue [queueId] from [seed], begun [at], and what it offered: the offers waiting for an outcome, every song offered, each one's reason. */
    private class Run(val queueId: String, val seed: String, val at: Long, var session: MoodSession) {
        var lastAt: Long = at
        val waiting = HashMap<String, MoodOffer>()
        val offered = HashSet<String>()
        val reasons = HashMap<String, MoodReason>()
    }

    private val lock = Mutex()
    private var run: Run? = null
    private val shown = MutableStateFlow<MoodNow?>(null)

    /** The mood kept now, for the player; null when none. */
    val now: StateFlow<MoodNow?> = shown.asStateFlow()

    /**
     * The queues changed: a session starts or ends with the queue playing's mood, and the mood's songs come when none waits.
     * The queue of the Camp live now ([liveCamp]) takes no songs from here, so a mood kept there rests.
     */
    suspend fun follow(book: QueueBook, liveCamp: String? = null): QueueChange? = lock.withLock {
        val queue = book.current
        val seed = queue?.takeUnless { onLiveCamp(it, liveCamp) }?.mood
        if (queue == null || seed == null) {
            run = null
            shown.value = null
            return@withLock null
        }
        val current = run?.takeIf { it.queueId == queue.id && it.seed == seed }
            ?: Run(queue.id, seed, clock(), MoodSession.start(seed).copy(soundFirst = random.nextBoolean())).also { run = it }
        if (coming(queue).isEmpty()) ahead(current, queue, keep = 0) else null.also { show(current) }
    }

    /** [play] of the mood's queue closed: the session learns from it, and the songs after the next one are picked again. */
    suspend fun heard(play: LoggedPlay, book: QueueBook): QueueChange? = lock.withLock {
        val current = run ?: return@withLock null
        val queue = book.current?.takeIf { it.id == current.queueId && it.mood == current.seed } ?: return@withLock null
        val path = play.song.path
        if ((play.startedAt < current.at && path != current.seed) || queue.items.none { it.song.path == path }) return@withLock null
        val now = clock()
        if (now - current.lastAt - play.realMs >= REST_MS) current.session = current.session.rested()
        current.lastAt = now
        val event = suggestions.moodEvent(play, current.at) ?: return@withLock null.also { show(current) }
        val session = current.session
        val picked = play.start?.by == StartedBy.PICKED && path != current.seed && path !in current.offered
        current.session = session.after(event.copy(picked = picked))
        val found = session.chips && !current.session.chips
        current.waiting.remove(path)?.let { log.offer(it.copy(outcome = codeOf(event.heard), outcomeAt = now)) }
        // What waited was picked while the session had lost its way.
        ahead(current, queue, keep = if (found) 0 else 1)
    }

    /** A recovery chip: every song to come is picked again; with no song to start from the queue stays as it is, and with no other to put in only those turned down leave it. */
    suspend fun chip(chip: MoodChip, book: QueueBook): QueueChange? = lock.withLock {
        val current = run ?: return@withLock null
        val queue = book.current?.takeIf { it.id == current.queueId } ?: return@withLock null
        current.session = when (chip) {
            MoodChip.FIRST_SONG -> suggestions.firstSong(current.session, queue.current?.song?.path)
            MoodChip.CHANGE_IT_UP -> suggestions.changeItUp(current.session, queue.current?.song?.path, queue.notToSuggest)
        } ?: return@withLock null
        ahead(current, queue, keep = 0, again = true)
    }

    /** Not now, Never or a favourite during the session ([event]); the next song goes too when it is the one held out. */
    suspend fun told(event: MoodEvent, book: QueueBook): QueueChange? = lock.withLock {
        val current = run ?: return@withLock null
        val queue = book.current?.takeIf { it.id == current.queueId } ?: return@withLock null
        current.session = current.session.after(event)
        val held = when (event) {
            is MoodEvent.NotNow -> event.path to NOT_NOW
            is MoodEvent.Never -> event.path to NEVER
            else -> null
        }
        held?.let { (path, outcome) -> current.waiting.remove(path)?.let { log.offer(it.copy(outcome = outcome, outcomeAt = clock())) } }
        ahead(current, queue, keep = if (held != null && coming(queue).firstOrNull()?.song?.path == held.first) 0 else 1)
    }

    /** The mood's songs to come in [queue]. */
    private fun coming(queue: Queue): List<QueueItem> = queue.items.drop(queue.index + 1).filter { it.suggested == Suggested.MOOD }

    /**
     * The first [keep] of the mood's songs to come stay, the others go ("replaced"), and new picks fill up to [AHEAD]. After a
     * chip ([again]) the others may be picked again, and when no song but them is, they all stay. Without [again], with too
     * few songs to pick, as many more stay as are missing, the next ones first. A song turned down always goes. Null when none
     * goes and none is picked.
     */
    private suspend fun ahead(current: Run, queue: Queue, keep: Int, again: Boolean = false): QueueChange? {
        val coming = coming(queue)
        val down = suggestions.turnedDown(coming.map { it.song })
        val may = coming.filterIndexed { i, item -> item.song.path !in down && (i < keep || item.song.path !in current.session.banned) }
        var kept = may.take(keep)
        val now = clock()
        val offered = current.session.played.count { it in current.offered }
        val avoid = if (again) queue.notToSuggest - coming.map { it.song.path }.toSet() else queue.notToSuggest
        suspend fun picked() =
            suggestions.moodPicks(current.session, queue.items.take(queue.index + 1).map { it.song } + kept.map { it.song }, avoid, AHEAD - kept.size, offered + kept.size)
        var picks = picked()
        while (!again && picks.size < AHEAD - kept.size && kept.size < may.size) {
            // Picked anew each time, to follow the one more that stays.
            kept = may.take(kept.size + 1)
            picks = picked()
        }
        val first = offered + kept.size
        // After a chip with no other song to pick, those that may stay do.
        if (again && may.map { it.song.path }.containsAll(picks.map { it.song.path })) {
            kept = may
            picks = emptyList()
        }
        val gone = coming - kept.toSet()
        // Nothing goes and nothing comes: no change, or the queues would be followed again, and again, as long as a song plays.
        if (gone.isEmpty() && picks.isEmpty()) {
            show(current)
            return null
        }
        gone.forEach { item -> current.waiting.remove(item.song.path)?.let { log.offer(it.copy(outcome = REPLACED, outcomeAt = now)) } }
        current.session = current.session.offered(picks)
        picks.forEachIndexed { i, pick ->
            val offer = MoodOffer(current.at, now, pick.song.path, first + i, pick.chance, pick.explore, codeOf(pick.reason.kind), sim = codeOf(pick.sim))
            current.waiting[pick.song.path] = offer
            current.offered += pick.song.path
            current.reasons[pick.song.path] = pick.reason
            log.offer(offer)
        }
        show(current)
        val songs = picks.map { it.song.ref }
        val out = gone.map { it.uid }
        return { book ->
            // Only those still to come: one that came on meanwhile plays on.
            val still = book.queue(current.queueId)?.let { coming(it) }.orEmpty().map { it.uid }
            book.removeUids(current.queueId, still.filter { it in out }).moodAhead(current.queueId, songs, kept.size)
        }
    }

    private fun show(current: Run) {
        shown.value = MoodNow(current.queueId, current.reasons.toMap(), current.session.chips)
    }

    private companion object {
        /** The mood's songs kept after the song playing. */
        const val AHEAD = 3

        /** This long without music rests the session. */
        const val REST_MS: Long = 30 * 60_000L

        const val REPLACED = "replaced"
        const val NOT_NOW = "not_now"
        const val NEVER = "never"
    }
}

/** Keep this mood's keeper and the player's chips, one per process. */
object MoodGraph {
    private var keeper: MoodKeeper? = null
    private val chips = MutableSharedFlow<MoodChip>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The chips tapped on the player, for the playback service. */
    val tapped: SharedFlow<MoodChip> = chips.asSharedFlow()

    @Synchronized
    fun keeper(context: Context): MoodKeeper = keeper ?: MoodKeeper(SuggestionsGraph.suggestions(context), StatsGraph.log(context.applicationContext), System::currentTimeMillis).also { keeper = it }

    /** A recovery chip tapped on the player. */
    fun chip(chip: MoodChip) {
        chips.tryEmit(chip)
    }
}

/**
 * Keep this mood in the playback service: the keeper follows the queues, each play that closes, the chips, and new Not
 * now, Never and favourites, one at a time on the main thread, and each change goes to the queues before the next.
 */
class MoodPart : ServicePart {
    private var scope: CoroutineScope? = null

    override fun start(service: PlaybackService, session: MediaLibraryService.MediaLibrarySession) {
        val scope = partScope().also { scope = it }
        val core = PlayerGraph.core(service)
        val keeper = MoodGraph.keeper(service)
        // One at a time, each change made before the next is worked out, so the song kept next is always the one coming.
        val work = Channel<suspend () -> QueueChange?>(Channel.UNLIMITED)
        scope.launch { for (next in work) next()?.let(core::change) }
        scope.launch { combine(core.book, CampPart.liveCamp, ::Pair).collect { work.send { keeper.follow(core.book.value, CampPart.liveCamp.value) } } }
        scope.launch { StatsGraph.counter(service).closed.collect { play -> work.send { keeper.heard(play, core.book.value) } } }
        scope.launch { MoodGraph.tapped.collect { chip -> work.send { keeper.chip(chip, core.book.value) } } }
        scope.launch {
            Lyrify.settings(service).settings.map { it.suggestions }.distinctUntilChanged().runningFold(null as Pair<SuggestionSettings, SuggestionSettings>?) { last, now ->
                (last?.second ?: now) to now
            }.collect { pair ->
                val (before, after) = pair ?: return@collect
                val was = before.never.map { it.song.path }.toSet()
                after.never.map { it.song.path }.filter { it !in was }.forEach { path -> work.send { keeper.told(MoodEvent.Never(path), core.book.value) } }
                val snoozed = before.notNow.map { it.song.path }.toSet()
                after.notNow.map { it.song.path }.filter { it !in snoozed }.forEach { path -> work.send { keeper.told(MoodEvent.NotNow(path), core.book.value) } }
            }
        }
        scope.launch {
            // From the first state that was read: against one that could not be, every kept favourite would look just loved.
            LibraryGraph.playlists(service).state.filter { it.readable }.map { state -> state.favouriteSongs.mapTo(HashSet()) { it.path } }.distinctUntilChanged()
                .runningFold(null as Pair<Set<String>, Set<String>>?) { last, now -> (last?.second ?: now) to now }
                .collect { pair ->
                    val (before, after) = pair ?: return@collect
                    (after - before).forEach { path -> work.send { keeper.told(MoodEvent.Loved(path), core.book.value) } }
                }
        }
    }

    override fun stop() {
        scope?.cancel()
        scope = null
    }
}
