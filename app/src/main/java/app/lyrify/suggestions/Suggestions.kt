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
import app.lyrify.player.partScope
import app.lyrify.settings.Adventure
import app.lyrify.settings.HeldSong
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.similar.SimilarGraph
import app.lyrify.sound.SoundAnalysis
import app.lyrify.sound.SoundPoint
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.MoodOffer
import app.lyrify.stats.PlayLogStore
import app.lyrify.stats.StartedBy
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.codeOf
import app.lyrify.stats.dayOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import kotlin.math.max
import kotlin.random.Random
import kotlinx.datetime.toJavaDayOfWeek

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
data class Feed(val queueId: String, val by: Suggested, val songs: List<Pair<Long, SongRef>>)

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

/** Suggestions health and when it was worked out (wall-clock millis). */
data class HealthNow(val health: Health, val at: Long)

/** For you's [picks], when their list was made (wall-clock millis; null for one of 4.7.0), and the [day] it is for. */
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
 * Keep this mood also reads the [playlists] (each one's songs, by its id), the script of a song's [lyrics] when known, and
 * each song's [sound] from the sound analysis (by path; none until it has run).
 *
 * The plays are read whole once a day (a restore or an import may add old ones), and otherwise only from a while before
 * the latest one, so a play still going, written again as it closes, is read as it is now. The taste is built again
 * when the plays, the library or Favourites changed, at most every minute, and every few minutes as recency fades; a
 * list already made needs only the plays.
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
    private val weeklyFile: File? = null,
    private val queueReasonsFile: File? = null,
) {
    private val lock = Mutex()
    private var plays: List<LoggedPlay> = emptyList()
    private var wholeAt: Long? = null
    private var playsChanged = false
    private var built: Taste? = null
    private var builtFrom: Pair<Library, Map<String, Long>>? = null
    private var today: KeptMix? = null
    private var thisWeek: KeptMix? = null
    private var queueReasons: KeptReasons? = null
    private var checked: HealthNow? = null
    private var alike: Pair<Taste, Likeness>? = null

    /** The taste now; null while the library is read or the play log was never read. */
    suspend fun taste(): Taste? = withContext(compute) { lock.withLock { current()?.second } }

    /** What the user held out of suggestions, as the settings have it now. */
    private suspend fun held(): SuggestionSettings = settings.settings.first().suggestions

    /**
     * The library and the taste now, the taste built again when it is due (see the class), or whenever the plays changed
     * when it must hold [exactly] the plays read (Suggestions health replays the plays against it).
     */
    private suspend fun current(exactly: Boolean = false): Pair<Library, Taste>? = read()?.let { it to tasteTo(it, exactly) }

    /** The library now, the plays read; null while the library is read or the play log was never read. */
    private suspend fun read(): Library? = library()?.takeIf { read(clock()) }

    private suspend fun tasteTo(library: Library, exactly: Boolean = false): Taste {
        val now = clock()
        val liked = favourites().mapNotNull { (ref, at) -> library.resolver.find(ref)?.let { it.path to at } }.toMap()
        val old = built
        val same = builtFrom?.let { it.first === library && it.second == liked } == true
        if (old != null && same && now - old.now < STALE_MS && (!playsChanged || (!exactly && now - old.now < REBUILD_MS))) return old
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
        if (wholeAt?.let { now - it < WHOLE_EVERY_MS } != true) {
            val all = quietly { log.all() } ?: return wholeAt != null
            if (all != plays) playsChanged = true
            plays = all
            wholeAt = now
            return true
        }
        val from = (plays.lastOrNull()?.startedAt ?: now) - REREAD_MS
        val fresh = quietly { log.since(from) } ?: return true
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
     * Each song with the reason it came for when the list was made, which stays as said; only two are ever taken back
     * ([stillTrue]). A look only: what shows a list keeps to that one by [stillForYou].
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
            val anew = !newest && kept?.at != null && (kept.by != settings.adventure || (today != null && !stays && !kept.few && playedSince(kept.at, now) >= FOR_YOU_SONGS))
            val mix = kept?.takeUnless { anew } ?: run {
                // With the play of a moment ago too: a song just skipped doesn't come back.
                val taste = tasteTo(library, exactly = true)
                val picks = forYou(taste, library, mixOf(settings.adventure, taste.outcomes), taste.recentPaths + held, random, zone)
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
     * held out and the lines no longer true. Makes none and changes nothing. A list no longer kept ([LISTS_BEFORE]) goes by
     * what is shown of it.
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

    /** The songs heard or skipped since [at]; one others chose, one still going and one dated ahead are none. */
    private fun playedSince(at: Long, now: Long): Int =
        plays.takeLastWhile { it.startedAt >= at }.count { it.startedAt <= now && it.end != null && (it.counted || earlySkip(it)) && !othersChose(it) }

    /**
     * Why the song at [path] in the library is in the [weekly] mix made last, or in the For you made [at], the last or one
     * of the [LISTS_BEFORE] before it, whatever day it is now: read as kept, never made here. Null when nothing says.
     */
    suspend fun keptReason(weekly: Boolean, path: String, at: Long? = null): Reason? = withContext(compute) {
        lock.withLock {
            val library = read() ?: return@withLock null
            val last = (if (weekly) thisWeek else today) ?: load(if (weekly) weeklyFile else forYouFile, KeptMix.serializer())
            val mix = last?.madeAt(at)
            val song = library.resolver.find(SongRef(path)) ?: return@withLock null
            stillTrue(listOf(song to mix?.songs?.firstOrNull { library.resolver.find(SongRef(it.path, it.id))?.path == path }?.why), library).single()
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
            val usual = mixOf(settings.adventure, taste.outcomes)
            // About half to rediscover or new (For you has about a third); after a quiet week, mostly songs loved before.
            val share = if (quiet) Mix(QUIET_EXPLORE, QUIET_DISCOVER) else usual.copy(explore = max(usual.explore, WEEKLY_EXPLORE))
            val picks = forYou(taste, library, share, if (quiet) held else taste.recentPaths + held, random, zone, WEEKLY_SONGS)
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
     * untrue: "Not played since March" and "You hear it to the end every time". Told by the plays just read, not the taste,
     * which may be a minute behind them; a play still going (one that began in KJB and has no end) takes nothing back.
     */
    private fun stillTrue(kept: List<Pair<Song, JsonElement?>>, library: Library): List<Reason?> {
        val reasons = kept.map { (song, why) -> song to reasonIn(why) }
        val told = reasons.filter { (_, reason) -> reason is Reason.NotSince || reason == Reason.HeardToEnd }.map { (song) -> song }
        val paths = told.mapTo(HashSet()) { it.path }
        val ids = told.mapNotNullTo(HashSet()) { it.ref.mediaStoreId }
        // One walk for all the songs, as each play logged asks again. The resolver finds a play's song by its path, or else
        // its id, or not at all: only a play with one of the ids at another path has to ask it.
        val heard = if (told.isEmpty()) emptyMap() else plays.filter { it.song.path in paths || it.song.mediaStoreId in ids }
            .groupBy { play -> play.song.path.takeIf { it in paths } ?: library.resolver.find(play.song)?.path }
        return reasons.map { (song, reason) ->
            val mine = heard[song.path].orEmpty()
            when (reason) {
                is Reason.NotSince -> reason.takeIf { mine.none { it.startedAt > reason.lastPlayedAt && (it.end != null || it.start == null) && !earlySkip(it) } }
                Reason.HeardToEnd -> reason.takeIf { everyTime(mine.count { heardToEnd(it, song.durationMs) }, mine.count { earlySkip(it) }, mine.count { it.end != null }) }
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

    /** Why a suggestion put the song at [path] in the library into queue [queueId]; null when nothing stood out, or it is no longer known. */
    suspend fun queueReason(queueId: String, path: String): Reason? = withContext(compute) {
        lock.withLock {
            val songs = queueReasons().queues.firstOrNull { it.id == queueId }?.songs ?: return@withLock null
            val (library) = current() ?: return@withLock reasonIn(songs.firstOrNull { it.path == path }?.why)
            val song = library.resolver.find(SongRef(path)) ?: return@withLock null
            // The latest: a song that moved and came again is there under both its paths.
            stillTrue(listOf(song to songs.lastOrNull { library.resolver.find(SongRef(it.path, it.id))?.path == path }?.why), library).single()
        }
    }

    /** Keep this mood's similarity for [taste]: built again with each taste, with the playlists and artist genres of then. */
    private suspend fun likeness(library: Library, taste: Taste): Likeness = alike?.takeIf { it.first === taste }?.second ?: run {
        val lists = quietly { playlists() }.orEmpty().mapValues { (_, refs) -> refs.mapNotNull { library.resolver.find(it)?.path } }
        val genres = quietly { similar.genres(library.artists.map { it.name }) }.orEmpty()
        Likeness(library, taste.follows, lists, taste.similar, genres, lyrics)
    }.also { alike = taste to it }

    /**
     * What Keep this mood ranks with now for a session from [seed]: none of [inQueue] (the queue's songs), none held out;
     * with version B, how alike songs sound, once the analysis has the seed.
     */
    private suspend fun moodContext(library: Library, taste: Taste, inQueue: Set<String>, seed: String): MoodContext {
        val likeness = likeness(library, taste)
        val heard = quietly { sound() }.orEmpty().takeIf { seed in it }?.let { points -> SoundLikeness(likeness) { points[it.path] } }
        return MoodContext(library, likeness, taste, inQueue + held().heldPaths(clock(), library), clock(), zone(), heard)
    }

    /**
     * Keep this mood's [count] picks for [session] after [before] (the queue's songs up to them, the latest last), none of
     * [inQueue] and none held out, the first at [firstSlot] of the session; none while the library is read.
     */
    suspend fun moodPicks(session: MoodSession, before: List<SongRef>, inQueue: Set<String>, count: Int, firstSlot: Int): List<MoodPick> = withContext(compute) {
        lock.withLock {
            val (library, taste) = current() ?: return@withLock emptyList()
            val songs = before.takeLast(MOOD_BEFORE).mapNotNull { library.resolver.find(it) }
            moodPicks(session, moodContext(library, taste, inQueue, session.seed), songs, count, random, firstSlot)
        }
    }

    /**
     * What [play] tells a mood session that began at [since]: how it was heard, whether its song was played in the 7 days
     * before, and a seek back; null when it says nothing, or its song is not in the library.
     */
    suspend fun moodEvent(play: LoggedPlay, since: Long): MoodEvent.Played? = withContext(compute) {
        lock.withLock {
            val (library, taste) = current() ?: return@withLock null
            val song = library.resolver.find(play.song) ?: return@withLock null
            val heard = heardOf(play, song.durationMs, taste.weights) ?: return@withLock null
            val lately = taste.songs[song.path]?.times?.any { it in (since - HEARD_LATELY_MS) until since } == true
            MoodEvent.Played(song.path, heard, lately, seekedBack(play))
        }
    }

    /** "Change it up" for [session], none of [inQueue]; the session as it is while the library is read. */
    suspend fun changeItUp(session: MoodSession, inQueue: Set<String>): MoodSession = withContext(compute) {
        lock.withLock {
            val (library, taste) = current() ?: return@withLock session
            session.changeItUp(moodContext(library, taste, inQueue, session.seed))
        }
    }

    /** "Never suggest this"; false when the settings could not be written. */
    suspend fun never(song: SongRef): Boolean = settings.update { it.copy(suggestions = it.suggestions.never(song, clock())) }

    /** "Not now": out of suggestions for 30 days. */
    suspend fun notNow(song: SongRef): Boolean = settings.update { it.copy(suggestions = it.suggestions.notNow(song, clock())) }

    /** "Allow again", and Undo after Never or Not now. */
    suspend fun allow(song: SongRef): Boolean = settings.update { it.copy(suggestions = it.suggestions.allow(song)) }

    /** Autoplay's songs to play after [queue], none of [inQueue] (the queue's own), none played lately, none held out. */
    suspend fun autoplay(queue: List<Song>, inQueue: Set<String>): List<Pick> = withContext(compute) {
        lock.withLock {
            val (library, taste) = current() ?: return@withLock emptyList()
            val settings = held()
            val avoid = inQueue + taste.recentPaths + settings.heldPaths(clock(), library)
            val mix = mixOf(settings.adventure, taste.outcomes)
            autoplay(taste, library, mix, queue, avoid, random, zone(), lead = leading(plays, library, clock()).songs, close = closeShare(settings.adventure, mix))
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
     * queue keeping a mood none either (Keep this mood picks its songs, [MoodKeeper]). None of the songs at [without]. Off
     * the main thread, even for a queue of thousands of songs. Why each came is kept first, so Up next has its line as the
     * song comes in.
     */
    suspend fun feed(queue: Queue, repeat: Repeat, autoplay: Boolean, ended: Boolean = queue.index == queue.items.lastIndex, without: Set<String> = emptySet()): List<Feed> = withContext(compute) feed@{
        if (queue.source.kind == SourceKind.BOOK || queue.items.isEmpty() || queue.mood != null) return@feed emptyList()
        val library = library() ?: return@feed emptyList()
        val inQueue = queue.items.mapTo(HashSet(without)) { it.song.path }
        val out = ArrayList<Feed>()
        val put = ArrayList<Pick>()
        if (queue.shuffleStep == ShuffleStep.SMART) {
            val playing = queue.current?.let { library.resolver.find(it.song) }
            val upcoming = queue.items.drop(queue.index + 1).mapNotNull { item -> library.resolver.find(item.song)?.let { item to it } }
            val started = queue.source.key.takeIf { queue.source.kind == SourceKind.ALBUM }
            val inserts = smart(playing, upcoming.map { (item, song) -> Upcoming(song, item.suggested != null) }, inQueue, started)
            val after = { at: Int -> if (at < 0) queue.current?.uid else upcoming.getOrNull(at)?.first?.uid }
            val songs = inserts.mapNotNull { insert -> after(insert.after)?.let { it to insert.pick.song.ref } }
            if (songs.isNotEmpty()) out += Feed(queue.id, Suggested.SMART_SHUFFLE, songs)
            inserts.mapTo(put) { it.pick }
        }
        if (autoplay && repeat == Repeat.OFF && ended) {
            val last = queue.items.last().uid
            val picks = autoplay(queue.items.mapNotNull { library.resolver.find(it.song) }, inQueue)
            if (picks.isNotEmpty()) out += Feed(queue.id, Suggested.AUTOPLAY, picks.map { last to it.song.ref })
            put += picks
        }
        if (put.isNotEmpty()) keep(queue, library, put)
        out
    }

    /** [feed], whose songs [put] puts in: when they don't go in after all, the reasons are again as they were. Whether they went in. */
    suspend fun feed(queue: Queue, repeat: Repeat, autoplay: Boolean, ended: Boolean, without: Set<String>, put: (List<Feed>) -> Boolean): Boolean {
        val before = withContext(compute) { lock.withLock { queueReasons() } }
        var went = false
        try {
            went = put(feed(queue, repeat, autoplay, ended, without))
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

    private suspend fun smart(playing: Song?, upcoming: List<Upcoming>, inQueue: Set<String>, startedAlbum: String?): List<Insert> = withContext(compute) {
        lock.withLock {
            val (library, taste) = current() ?: return@withLock emptyList()
            val settings = held()
            val avoid = inQueue + taste.recentPaths + settings.heldPaths(clock(), library)
            val mix = mixOf(settings.adventure, taste.outcomes)
            smartInserts(taste, library, mix, playing, upcoming, avoid, random, zone(), startedAlbum, leading(plays, library, clock()).songs, closeShare(settings.adventure, mix))
        }
    }

    /** The mix right now, for Why this? and Settings. */
    suspend fun mix(): Mix = withContext(compute) {
        lock.withLock { current()?.second?.let { mixOf(held().adventure, it.outcomes) } ?: startOf(held().adventure) }
    }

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
    )

    /** [why]: read on its own ([reasonIn]), so one this KJB does not know costs its line, never the list. */
    @Serializable
    private data class StoredPick(val path: String, val id: Long? = null, val bucket: Bucket, val why: JsonElement? = null)

    /** Why suggestions came into the latest queues, the latest last: in a file of its own, as the queues go whole into a backup. */
    @Serializable
    private data class KeptReasons(val queues: List<QueueReasons> = emptyList())

    @Serializable
    private data class QueueReasons(val id: String, val songs: List<QueueReason>)

    /** [id]: the song's id hint, by which it is found once its file moved. */
    @Serializable
    private data class QueueReason(val path: String, val id: Long? = null, val why: JsonElement)

    private companion object {
        /** The play log is read whole this often; in between only from [REREAD_MS] before the latest play. */
        const val WHOLE_EVERY_MS: Long = 24 * 3_600_000L
        const val REREAD_MS: Long = 6 * 3_600_000L

        /** The taste is built again at most this often for new plays, and at least this often as recency fades. */
        const val REBUILD_MS: Long = 60_000
        const val STALE_MS: Long = 10 * 60_000L

        const val TMP: String = ".tmp"

        /** A new For you shorter than this doesn't take the old one's place. */
        const val LEAST_ANEW: Int = 10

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
    private var suggestions: Suggestions? = null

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
            weeklyFile = File(app.filesDir, "weekly-mix.json"),
            queueReasonsFile = File(app.filesDir, "queue-reasons.json"),
        )
    }.also { suggestions = it }
}

/**
 * Suggestions in the playback service: Autoplay's songs after the queue's end and Smart shuffle's among its songs, put in
 * as the queue playing, its song, its length, Shuffle, Repeat or Autoplay change; Autoplay's songs still to come leave
 * when Autoplay is turned off or Repeat on. Once a search (a run of early skips) has found a song, what still waits is
 * picked again, close to that song; and when Familiar, Mix or Discover is chosen. A queue KJB starts on before the
 * library is read gets its songs as music first plays, so the start does no picking.
 */
class SuggestionsPart : ServicePart {
    private var scope: CoroutineScope? = null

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
        scope.launch {
            var searching = false
            counter.closed.collectLatest { closed ->
                // However late this runs, the song after it does not end the search unseen.
                val lead = suggestions.lead(upTo = closed.startedAt) ?: return@collectLatest
                searching = lead.searching || (searching && lead.songs.isNotEmpty())
                if (!searching) return@collectLatest
                counter.written.first { suggestions.lead()?.songs?.isNotEmpty() == true }
                searching = false
                due.value = core.book.value.current?.let(::Due)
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
                        again(core, suggestions, asked.queue, repeat, on)
                    } else {
                        // As it is now: its songs may have changed places since.
                        val feeds = core.book.value.current?.let { suggestions.feed(it, repeat, on) }.orEmpty()
                        if (feeds.isNotEmpty()) core.upkeep { book -> feeds.fold(book) { fed, feed -> fed.suggest(feed.queueId, feed.songs, feed.by) } }
                    }
                    due.compareAndSet(asked, null)
                }
        }
    }

    /**
     * The suggestions still to come in the queue playing picked again, out and in as one change and only for new ones, so Up
     * next never runs empty; those the user placed stay. When the user changed the queue while the songs were picked,
     * theirs stands: they are picked for the queue as it is then, none that left it since [asked].
     */
    private suspend fun again(core: PlayerCore, suggestions: Suggestions, asked: Queue, repeat: Repeat, autoplay: Boolean) {
        while (true) {
            val queue = core.book.value.current?.takeIf { it.id == asked.id } ?: return
            val gone = asked.items.map { it.song.path }.toSet() - queue.items.map { it.song.path }.toSet()
            val left = core.book.value.unsuggest(queue.id, Suggested.AUTOPLAY, evenPlaced = false).unsuggest(queue.id, Suggested.SMART_SHUFFLE, evenPlaced = false).queue(queue.id) ?: return
            val ended = left.index == left.items.lastIndex || queue.items.drop(queue.index + 1).any { it.suggested == Suggested.AUTOPLAY }
            val went = suggestions.feed(left, repeat, autoplay, ended, without = gone) { feeds ->
                var same = false
                core.upkeep { book ->
                    same = book.current?.copy(positionMs = queue.positionMs, updatedAt = queue.updatedAt) == queue
                    if (same) feeds.fold(book) { fed, feed -> fed.unsuggest(feed.queueId, feed.by, evenPlaced = false).suggest(feed.queueId, feed.songs, feed.by) } else book
                }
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
 * [AHEAD] of its songs after the song playing, picked again after each play that closes ([heard], the next song fixed),
 * a recovery chip ([chip]), and a Not now, Never or favourite ([told]). A pause of [REST_MS] or more rests the session
 * ([MoodSession.rested]). Each song offered goes to the impression log ([log]) with its chance and the similarity it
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

    /** The queues changed: a session starts or ends with the queue playing's mood, and the mood's songs come when none waits. */
    suspend fun follow(book: QueueBook): QueueChange? = lock.withLock {
        val queue = book.current
        val seed = queue?.mood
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
        val event = suggestions.moodEvent(play, current.at) ?: return@withLock null
        val now = clock()
        val session = if (now - current.lastAt >= REST_MS) current.session.rested() else current.session
        val picked = play.start?.by == StartedBy.PICKED && path != current.seed && path !in current.offered
        current.session = session.after(event.copy(picked = picked))
        current.lastAt = now
        current.waiting.remove(path)?.let { log.offer(it.copy(outcome = codeOf(event.heard), outcomeAt = now)) }
        ahead(current, queue, keep = 1)
    }

    /** A recovery chip: every song to come is picked again. */
    suspend fun chip(chip: MoodChip, book: QueueBook): QueueChange? = lock.withLock {
        val current = run ?: return@withLock null
        val queue = book.current?.takeIf { it.id == current.queueId } ?: return@withLock null
        current.session = when (chip) {
            MoodChip.FIRST_SONG -> current.session.firstSong()
            MoodChip.CHANGE_IT_UP -> suggestions.changeItUp(current.session, queue.items.mapTo(HashSet()) { it.song.path })
        }
        ahead(current, queue, keep = 0)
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

    /** The first [keep] of the mood's songs to come stay, the others go ("replaced"), and new picks fill up to [AHEAD]. */
    private suspend fun ahead(current: Run, queue: Queue, keep: Int): QueueChange {
        val coming = coming(queue)
        val kept = coming.take(keep)
        val now = clock()
        coming.drop(keep).forEach { item -> current.waiting.remove(item.song.path)?.let { log.offer(it.copy(outcome = REPLACED, outcomeAt = now)) } }
        val before = queue.items.take(queue.index + 1).map { it.song } + kept.map { it.song }
        val first = current.session.played.count { it in current.offered } + kept.size
        val picks = suggestions.moodPicks(current.session, before, queue.items.mapTo(HashSet()) { it.song.path }, AHEAD - kept.size, first)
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
        return { book -> book.moodAhead(current.queueId, songs, kept.size) }
    }

    private fun show(current: Run) {
        shown.value = MoodNow(current.queueId, current.reasons.toMap(), current.session.chips)
    }

    private companion object {
        /** The mood's songs kept after the song playing. */
        const val AHEAD = 3

        /** A pause this long rests the session. */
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
        scope.launch { core.book.collect { work.send { keeper.follow(core.book.value) } } }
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
