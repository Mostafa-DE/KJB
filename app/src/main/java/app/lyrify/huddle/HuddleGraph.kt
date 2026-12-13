package app.lyrify.huddle

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import androidx.core.graphics.scale
import app.lyrify.BuildConfig
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.USER_AGENT
import app.lyrify.auto.CarCovers
import app.lyrify.auto.coverUri
import app.lyrify.downloads.Downloads
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import app.lyrify.logFailures
import app.lyrify.player.CoverFound
import app.lyrify.player.ReceivedFiles
import app.lyrify.stats.HeardTime
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayEvents
import app.lyrify.stats.StatsGraph
import app.lyrify.suggestions.FriendsSource
import app.lyrify.widget.centerCrop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom

/**
 * The player's plays for Friends sharing ([HuddleGraph.played]): a play is passed on once [SHARE_AFTER_MS] of it was heard
 * (half a shorter song), as the play counter hears it ([HeardTime]: the time played, not where the song stands, so a seek
 * or a play resumed at its place shares nothing yet), so skipping through songs shares nothing; each play once, and a lap
 * of Repeat one is a play of its own. A book's plays never come here (books/BookPlayFilter). The player's thread; never
 * blocks.
 *
 * What the player does now goes to [now] ([Huddle.listening]) as it changes: a play or a resume, a pause, another song,
 * a seek, the end of the play friends see, and every [HEARTBEAT_MS] while it plays, from the place the player reports
 * every few seconds. An end tells friends it stopped: after a skip the next song's state follows in the same instant and
 * replaces it, after a switch to a book (whose plays never come here) or the queue's end it stands. A pause friends did
 * not see playing (a song KJB opened with, the queue's first waiting after it ended) tells nothing.
 */
class SharedPlays(private val share: (path: String, at: Long) -> Unit, private val now: (path: String, state: NowState, positionMs: Long, at: Long) -> Unit) : PlayEvents {
    private class Waiting(val path: String, val at: Long, val afterMs: Long, val heard: HeardTime)

    /** What friends were told last: of which play and song, the state, and when. */
    private class Told(val playId: Long, val path: String, val state: NowState, val at: Long)

    /** Plays begun and not shared yet, by play id. */
    private val waiting = LinkedHashMap<Long, Waiting>()

    private var told: Told? = null

    override fun onEvent(event: PlayEvent) {
        when (event) {
            is PlayEvent.Started -> {
                val afterMs = if (event.durationMs > 0) minOf(SHARE_AFTER_MS, event.durationMs / 2) else SHARE_AFTER_MS
                waiting[event.playId] = Waiting(event.song.path, event.at, afterMs, HeardTime(event.durationMs))
                while (waiting.size > MAX_WAITING) waiting.remove(waiting.keys.first())
            }
            is PlayEvent.Position -> {
                val state = if (event.playing) NowState.PLAYING else NowState.PAUSED
                val last = told
                // Another song, a play or a pause, or a minute playing since friends were told; paused, only while friends see you.
                if ((event.playing || (last != null && last.state != NowState.STOPPED)) &&
                    (last == null || last.playId != event.playId || last.state != state || (event.playing && event.at - last.at >= HEARTBEAT_MS))
                ) {
                    tell(event.playId, event.song.path, state, event.positionMs, event.at)
                }
                val play = waiting[event.playId] ?: return
                play.heard.position(event.positionMs, event.playing, event.at)
                if (play.heard.heardMs >= play.afterMs) {
                    waiting.remove(event.playId)
                    share(play.path, play.at)
                }
            }
            is PlayEvent.Seeked -> {
                waiting[event.playId]?.heard?.seeked(event.fromMs, event.toMs, event.at)
                told?.takeIf { it.playId == event.playId }?.let { tell(it.playId, it.path, it.state, event.toMs, event.at) }
            }
            is PlayEvent.Ended -> {
                waiting.remove(event.playId)
                val last = told
                if (last != null && last.playId == event.playId && last.state != NowState.STOPPED) {
                    // After a skip friends still see you: a pause shows on the next song. After the queue's end or a stop, nothing does.
                    if (event.how == PlayEnd.FINISHED || event.how == PlayEnd.STOPPED) {
                        tell(event.playId, event.song.path, NowState.STOPPED, event.positionMs, event.at)
                    } else {
                        now(event.song.path, NowState.STOPPED, event.positionMs, event.at)
                    }
                }
            }
        }
    }

    private fun tell(playId: Long, path: String, state: NowState, positionMs: Long, at: Long) {
        told = Told(playId, path, state, at)
        now(path, state, positionMs, at)
    }

    companion object {
        /** How long a play sounds before friends see it: past a skip, soon enough for "now playing". */
        const val SHARE_AFTER_MS: Long = 10_000

        /** While a song plays friends are told again this often, so a phone gone quiet stops showing as playing. */
        const val HEARTBEAT_MS: Long = 60_000

        /** Plays the player keeps open at once are two at most (a crossfade); a few more never pile up. */
        private const val MAX_WAITING = 8
    }
}

/** Huddle's objects, built by hand, one of each per process. */
object HuddleGraph {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + logFailures)

    /** Whether the phone's network is Wi-Fi or another unmetered one, as Huddle's network callback hears it. */
    val unmetered = MutableStateFlow(false)
    private var huddle: Huddle? = null
    @Volatile
    private var camp: Camp? = null
    private var files: SongFiles? = null
    private var push: HuddlePush? = null
    private var matcher: StateFlow<CardMatcher?>? = null
    private var photos: HuddlePhotos? = null
    private var campLog: CampLog? = null

    /** The hosts KJB reads invite links of: Huddle's Railway address (AndroidManifest.xml) and the user's own domain (plan Q3.2), pasted only until 4.1. */
    val hosts: List<String> = listOf(BuildConfig.HUDDLE_HOST, BuildConfig.HUDDLE_DOMAIN)

    /**
     * Huddle with `huddle.json`, its history in `plays.db` (the play log's helper) and the server at
     * [BuildConfig.HUDDLE_HOST], where its new invite links point too, and its live link there ([HuddleSocket]), told of
     * each new network the phone moves to.
     */
    @Synchronized
    fun huddle(context: Context): Huddle = huddle ?: run {
        val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
        // The server's clock is sampled on the clock since boot, which runs on in deep sleep (a Camp reads it there, camp-sync-audit.md 2).
        val server = HuddleClient(BuildConfig.HUDDLE_HOST, USER_AGENT, UrlConnectionHttp(), clock = System::currentTimeMillis, ticks = SystemClock::elapsedRealtimeNanos, log = log)
        val socket = HuddleSocket("wss://${BuildConfig.HUDDLE_HOST}/ws", USER_AGENT, scope, OkHttpSockets(), clock = System::currentTimeMillis, ticks = SystemClock::elapsedRealtimeNanos, log = log, jitter = Math::random)
        context.applicationContext.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    socket.networkChanged()
                    camp?.networkChanged()
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    unmetered.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }

                override fun onLost(network: Network) {
                    unmetered.value = false
                }
            },
        )
        val history = SqlHuddleLog(StatsGraph.db(context), log = log).also { campLog = it }
        Huddle(HuddleFiles.of(context), server, BuildConfig.HUDDLE_HOST, hosts, System::currentTimeMillis, SecureRandom(), scope, history, log, socket, openCamp = { camp?.openCampId() }, photos = photos(context), opens = { it.picture != null }).also { made ->
            // Song files hear friends' cards from Huddle's first sync on, and go on with what was under way.
            val link = object : FileFriends {
                override suspend fun friends(): List<Friend> = made.state.first().friends

                override suspend fun send(friendId: String, card: Card, lyrics: CardLyrics?): Boolean = made.send(friendId, card, lyrics = lyrics) != null

                override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer? = made.post(friendId, wake, make)
            }
            val app = context.applicationContext
            val songs = SongFiles(link, server, server, PhoneFiles(app), File(app.noBackupFilesDir, "received"), File(app.filesDir, "huddle-files.json"), BuildConfig.HUDDLE_HOST, hosts, System::currentTimeMillis, SecureRandom(), scope, log)
            files = songs
            made.plug(songs)
            scope.launch { songs.start() }
            // Settings > Huddle's Wi-Fi only moves the downloads still to come.
            scope.launch { Lyrify.settings(app).settings.map { it.huddle.wifiOnly }.distinctUntilChanged().drop(1).collect(songs::wifiOnlyChanged) }
            // A counted play ("Count a play after") of a friend's song marks its card played: "Not played yet" goes. Plays
            // counted before this listened (a widget's, a headset's) are read from the play log once the library is read,
            // only those since the last read.
            scope.launch {
                StatsGraph.counter(app).closed.onSubscription {
                    scope.launch {
                        val cards = made.unplayed().ifEmpty { return@launch }
                        val now = System.currentTimeMillis()
                        val found = matcher(app).filterNotNull().first()
                        val ids = playedCards(StatsGraph.log(app), made.state.first().playsReadAt, cards, songs.incoming.value, found) ?: return@launch
                        if (ids.isEmpty() || made.cardsPlayed(ids)) made.playsRead(now)
                    }
                }.collect { play ->
                    if (!play.counted) return@collect
                    val ids = playedCards(play.song.path, made.unplayed(), songs.incoming.value, matcher(app).value)
                    if (ids.isNotEmpty()) made.cardsPlayed(ids)
                }
            }
            // The Camp hears friends' Camp messages from Huddle's first sync on, and plays and sends song files through songs.
            camp = Camp(campLink(made), songs, scope, ticks = System::nanoTime, bootMs = SystemClock::elapsedRealtime, log = log, keeps = { Lyrify.settings(app).settings.first().camp.keep }).also(made::plug).also { plugged ->
                // The Camp log for Insights (ci1), kept from outside the Camp: what its screen reads.
                watchCamp(plugged.view, plugged.reactions, made.state, history, scope, System::currentTimeMillis)
            }
            // Notifications of what friends send while KJB is not in front, and this phone's wake-up address kept told. Plugged
            // after songs, so a friend's ask for your copy is kept or sent by the time its notice is weighed.
            push = HuddlePush(made, FirebaseTokens(app), PhoneNotices(app), scope, log, asks = songs.asks::value, openCamps = { Lyrify.settings(app).settings.first().huddle.openCamps }).also { notifications ->
                made.plug(notifications)
                scope.launch { notifications.keepAddress() }
            }
        }
    }.also { huddle = it }

    /**
     * This library's matcher for friends' songs ([CardMatcher.match]), one per process (fx5, item 16): made off the main
     * thread as the library is read, as KJB Downloads' saved card songs or answers change and as a friend's song file is
     * saved (fx8) ([cardMatchers]), so a sheet or page opened after the first has it on its first frame; null until then.
     * Downloads' list is read here once.
     */
    @Synchronized
    fun matcher(context: Context): StateFlow<CardMatcher?> = matcher ?: run {
        Downloads.load(context)
        cardMatchers(LibraryGraph.repository(context).state, Downloads.state, files(context).incoming.map { it.values.toList() }).stateIn(scope, SharingStarted.Eagerly, null)
    }.also { matcher = it }

    /** [flow] put in place of the app's matcher ([matcher]; null: made again at its next use), answering the one it replaced: for tests. */
    @Synchronized
    internal fun putMatcher(flow: StateFlow<CardMatcher?>?): StateFlow<CardMatcher?>? = matcher.also { matcher = flow }

    /**
     * Your photo and friends' (4.3, av1), in app-private `files/huddle-photos`, read off the main thread as it is made: the
     * faces draw them without making Huddle.
     */
    @Synchronized
    fun photos(context: Context): HuddlePhotos = photos ?: HuddlePhotoFiles(File(context.applicationContext.filesDir, "huddle-photos"), log = { Log.w(LOG_TAG, it) }).also { made ->
        scope.launch { made.load() }
    }.also { photos = it }

    /** The Camp (huddle/Camp.kt), plugged into Huddle as it is made. */
    @Synchronized
    fun camp(context: Context): Camp {
        huddle(context)
        return camp!!
    }

    /** Sending and receiving song files (huddle/SongFiles.kt), plugged into Huddle as it is made. */
    @Synchronized
    fun files(context: Context): SongFiles {
        huddle(context)
        return files!!
    }

    /** The Camp log (huddle/CampLog.kt), in Huddle's history, made with Huddle: Insights read it. */
    @Synchronized
    fun campLog(context: Context): CampLog {
        huddle(context)
        return campLog!!
    }

    /** Wake-ups and notifications (huddle/HuddlePush.kt), plugged into Huddle as it is made. */
    @Synchronized
    fun push(context: Context): HuddlePush {
        huddle(context)
        return push!!
    }

    /** Friends' plays for Suggestions (handoff/sg1-interfaces.md, section 3): the integration wires it in SuggestionsGraph. */
    fun friends(context: Context): FriendsSource = HuddleFriends(huddle(context))

    /**
     * Where the player's plays go for Friends sharing (player/PlaybackService.kt): each play heard long enough, and what the
     * player does now (with its song's cover, [Huddle.listening]), told on the player's thread so the newest is the last told.
     */
    fun plays(context: Context): PlayEvents {
        val app = context.applicationContext
        return SharedPlays({ path, at -> scope.launch { shared(app, path)?.let { (song, favourite) -> huddle(app).played(song, at, favourite) } } }) { path, state, positionMs, at ->
            huddle(app).listening(state, positionMs, at, coverOf = {
                // Read as the notification reads it, square from its middle as the widget's (sharpCover), at the best of
                // COVER_QUALITIES within Messages.COVER_MAX_BYTES: NoArt for a song without a cover of its own, or one no
                // quality fits; null for one not read now.
                (LibraryGraph.repository(app).state.value as? LibraryState.Ready)?.library?.song(path)?.let { song ->
                    withContext(Dispatchers.IO) {
                        CarCovers.read<CoverFound<ByteArray>>(app, coverUri(CarCovers.uris(app), song), { own ->
                            val crop = centerCrop(own.width, own.height, 1f)
                            val square = Bitmap.createBitmap(own, crop.x, crop.y, crop.width, crop.height).let { if (it.width > Messages.COVER_PX) it.scale(Messages.COVER_PX, Messages.COVER_PX) else it }
                            COVER_QUALITIES.asSequence().map { quality -> ByteArrayOutputStream().also { out -> square.compress(Bitmap.CompressFormat.JPEG, quality, out) }.toByteArray() }
                                .firstOrNull { it.size in 1..Messages.COVER_MAX_BYTES }?.let { jpeg -> CoverFound.Own(jpeg) } ?: CoverFound.NoArt
                        }) { CoverFound.NoArt }
                    }
                }
            }) { shared(app, path, now = true) }
        }
    }

    /**
     * The photo your profile carries (4.3, av1) from [square], the circle's square the owner cut: at [Messages.PHOTO_PX], else
     * [Messages.COVER_PX], at the best of [COVER_QUALITIES] within [Messages.PHOTO_MAX_BYTES]; null when none fits.
     */
    fun photoOf(square: Bitmap): NowCover? = listOf(Messages.PHOTO_PX, Messages.COVER_PX).asSequence().flatMap { px ->
        val scaled = if (square.width > px) square.scale(px, px) else square
        COVER_QUALITIES.asSequence().map { quality -> ByteArrayOutputStream().also { out -> scaled.compress(Bitmap.CompressFormat.JPEG, quality, out) }.toByteArray() }
    }.firstOrNull { it.size in 1..Messages.PHOTO_MAX_BYTES }?.let(::NowCover)

    /** The JPEG qualities a now's cover is tried at ([plays]), the best first. */
    private val COVER_QUALITIES = listOf(85, 70, 55, 40)

    /**
     * The song at [path] as friends get it, and whether it is a favourite: music only (no audiobook, podcast or book), its
     * tags as the library reads them, once it is read (the player can start first). For a [now], a Camp's song
     * this phone plays from a copy the host sent, not in the library ([Camp.playingSong], cj1), as the Camp tells it. Null
     * for no song, and when no friend gets your plays (nothing is read then).
     */
    private suspend fun shared(context: Context, path: String, now: Boolean = false): Pair<CardSong, Boolean>? {
        if (huddle(context).state.first().friends.none { it.sharePlays }) return null
        val library = (LibraryGraph.repository(context).state.first { it !is LibraryState.Loading } as? LibraryState.Ready)?.library ?: return null
        // A Camp file the player plays as it arrives keeps its kjbfile:// path once saved (CampFollower): its arriving song.
        val song = library.song(path) ?: ReceivedFiles.song(context, SongRef(path))?.takeIf { now } ?: return if (now) camp(context).playingSong(path)?.let { it to false } else null
        // A book's part the user marked can start before the player had the library: its play is no song's.
        if (song.isAudiobook || song.isPodcast || library.bookOf(path) != null) return null
        return Messages.song(song) to Lyrify.favourites(context).songs.first().any { it.path == path }
    }
}
