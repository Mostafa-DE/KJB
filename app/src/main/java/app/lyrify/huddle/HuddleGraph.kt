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
import app.lyrify.downloads.savedCards
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import app.lyrify.logFailures
import app.lyrify.player.CoverFound
import app.lyrify.player.ReceivedFiles
import app.lyrify.stats.OpenHelperSql
import app.lyrify.stats.PlayEvents
import app.lyrify.stats.StatsGraph
import app.lyrify.suggestions.FriendsSource
import app.lyrify.ui.picture
import app.lyrify.widget.centerCrop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path.Companion.toOkioPath
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom

/** Huddle's objects, built by hand, one of each per process. */
object HuddleGraph {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + logFailures)

    /** Whether the phone's network is Wi-Fi or another unmetered one, as Huddle's network callback hears it. */
    val unmetered = MutableStateFlow(false)
    private var huddle: Huddle? = null
    @Volatile
    private var camp: Camp? = null
    private var files: SongFiles? = null

    /** [PhoneFiles.start] of [files], once as they are made: a test that writes their book waits for it. */
    @Volatile
    internal var filesStart: Job? = null
        private set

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
        val serverTime = ServerTime(SystemClock::elapsedRealtimeNanos)
        val server = HuddleClient(BuildConfig.HUDDLE_HOST, USER_AGENT, UrlConnectionHttp(), clock = System::currentTimeMillis, ticks = SystemClock::elapsedRealtimeNanos, log = log, time = serverTime)
        val socket = HuddleSocket("wss://${BuildConfig.HUDDLE_HOST}/ws", USER_AGENT, scope, OkHttpSockets(), clock = System::currentTimeMillis, ticks = SystemClock::elapsedRealtimeNanos, log = log, jitter = Math::random, time = serverTime)
        hearNetworks(
            context.applicationContext.getSystemService(ConnectivityManager::class.java),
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
            log,
        )
        val history = SqlHuddleLog(OpenHelperSql(StatsGraph.db(context)), log = log).also { campLog = it }
        Huddle(HuddleFiles.of(context), server, BuildConfig.HUDDLE_HOST, hosts, System::currentTimeMillis, SecureRandom(), scope, history, log, socket, openCamp = { camp?.openCampId() }, photos = photos(context), opens = { it.picture != null }).also { made ->
            // Song files hear friends' cards from Huddle's first sync on, and go on with what was under way.
            val link = object : FileFriends {
                override suspend fun friends(): List<Friend> = made.state.first().friends

                override suspend fun send(friendId: String, card: Card, lyrics: CardLyrics?): Boolean = made.send(friendId, card, lyrics = lyrics) != null

                override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer? = made.post(friendId, wake, make)

                override val time = serverTime
            }
            val app = context.applicationContext
            val phone = PhoneFiles(app)
            val songs = SongFiles(link, server, server, phone, File(app.noBackupFilesDir, "received").toOkioPath(), File(app.filesDir, "huddle-files.json").toOkioPath(), BuildConfig.HUDDLE_HOST, hosts, System::currentTimeMillis, SecureRandom(), scope, log)
            files = songs
            made.plug(songs)
            filesStart = scope.launch { phone.start(songs) }
            // Settings > Huddle's Wi-Fi only moves the downloads still to come.
            scope.launch { Lyrify.settings(app).settings.map { it.huddle.wifiOnly }.distinctUntilChanged().drop(1).collect(songs::wifiOnlyChanged) }
            // A counted play ("Count a play after") of a friend's song marks its card played: "Not played yet" goes. Plays
            // counted before this listened (a widget's, a headset's) are read from the play log once the library is read,
            // only those written since the last read.
            scope.launch {
                StatsGraph.counter(app).closed.onSubscription {
                    scope.launch {
                        val cards = made.unplayed().ifEmpty { return@launch }
                        val found = matcher(app).filterNotNull().first()
                        val (ids, read) = playedCards(StatsGraph.log(app), made.state.first().playsRead, cards, songs.incoming.value, found) ?: return@launch
                        if (ids.isEmpty() || made.cardsPlayed(ids)) made.playsRead(read)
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
                watchCamp(plugged.view, plugged.reactions, made.state, history, scope, resumeGapMs = null, gapCheck = {}, clock = System::currentTimeMillis)
            }
            // Notifications of what friends send while KJB is not in front, and this phone's wake-up address kept told. Plugged
            // after songs, so a friend's ask for your copy is kept or sent by the time its notice is weighed.
            push = HuddlePush(made, FirebaseTokens(app), PhoneNotices(app), scope, log, asks = songs.asks::value, openCamps = { Lyrify.settings(app).settings.first().huddle.openCamps }).also { notifications ->
                made.plug(notifications)
                scope.launch { notifications.address.keep() }
                scope.launch { notifications.knocks(camp!!.view) }
            }
        }
    }.also { huddle = it }

    /** [callback] on [phone]'s network. Some phones on Android 11 now and then refuse one: asked again each minute till it is taken. */
    private fun hearNetworks(phone: ConnectivityManager?, callback: ConnectivityManager.NetworkCallback, log: (String) -> Unit, refused: Boolean = false) {
        try {
            phone?.registerDefaultNetworkCallback(callback)
            if (refused) log("huddle: the phone took the network callback")
        } catch (_: SecurityException) {
            if (!refused) log("huddle: the phone refused the network callback, asked again each minute")
            scope.launch(Dispatchers.Main) {
                delay(60_000)
                hearNetworks(phone, callback, log, refused = true)
            }
        }
    }

    /**
     * This library's matcher for friends' songs ([CardMatcher.match]), one per process (fx5, item 16): made off the main
     * thread as the library is read, as KJB Downloads' saved card songs or answers change and as a friend's song file is
     * saved (fx8) ([cardMatchers]), so a sheet or page opened after the first has it on its first frame; null until then.
     * Downloads' list is read here once. With each one the saved song files are looked for anew ([SongFiles.lookAgain]).
     */
    @Synchronized
    fun matcher(context: Context): StateFlow<CardMatcher?> = matcher ?: run {
        Downloads.load(context)
        cardMatchers(LibraryGraph.repository(context).state, Downloads.state.map { it.items.savedCards() to it.answers }, files(context).incoming.map { it.values.toList() }).onEach { files(context).lookAgain() }.stateIn(scope, SharingStarted.Eagerly, null)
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

    /** Sending and receiving song files (huddle/SongFilesCore.kt), plugged into Huddle as it is made. */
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
        return SharedPlays({ path, at -> scope.launch { huddle(app).sharedSong(path, LibraryGraph.repository(app).state, Lyrify.favourites(app).songs)?.let { (song, favourite) -> huddle(app).played(song, at, favourite) } } }) { path, state, positionMs, at ->
            huddle(app).listening(state, positionMs, at, coverOf = {
                // Read as the notification reads it, square from its middle as the widget's (sharpCover), at the best of
                // Messages.COVER_QUALITIES within Messages.COVER_MAX_BYTES: NoArt for a song without a cover of its own, or
                // one no quality fits; null for one not read now.
                (LibraryGraph.repository(app).state.value as? LibraryState.Ready)?.library?.song(path)?.let { song ->
                    withContext(Dispatchers.IO) {
                        CarCovers.read<CoverFound<ByteArray>>(app, coverUri(CarCovers.uris(app), song), { own ->
                            val crop = centerCrop(own.width, own.height, 1f)
                            val square = Bitmap.createBitmap(own, crop.x, crop.y, crop.width, crop.height).let { if (it.width > Messages.COVER_PX) it.scale(Messages.COVER_PX, Messages.COVER_PX) else it }
                            Messages.COVER_QUALITIES.asSequence().map { quality -> ByteArrayOutputStream().also { out -> square.compress(Bitmap.CompressFormat.JPEG, quality, out) }.toByteArray() }
                                .firstOrNull { it.size in 1..Messages.COVER_MAX_BYTES }?.let { jpeg -> CoverFound.Own(jpeg) } ?: CoverFound.NoArt
                        }) { CoverFound.NoArt }
                    }
                }
            }) {
                huddle(app).sharedSong(
                    path, LibraryGraph.repository(app).state, Lyrify.favourites(app).songs,
                    // A Camp file the player plays as it arrives keeps its kjbfile:// path once saved (CampFollower): its arriving song.
                    arriving = { ReceivedFiles.song(app, SongRef(path)) },
                    inCamp = { camp(app).playingSong(path) },
                )
            }
        }
    }
}
