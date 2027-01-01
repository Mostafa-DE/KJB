@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, ExperimentalObjCRefinement::class)

package app.lyrify.huddle

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.lyrify.SecureRandom
import app.lyrify.library.COVER_PIXELS_MAX
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.IosPlaylists
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongPicture
import app.lyrify.library.SongRef
import app.lyrify.library.scaledIn
import app.lyrify.phoneLog
import app.lyrify.player.CoverFound
import app.lyrify.player.IosPlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import app.lyrify.sinceBootNanos
import app.lyrify.stats.DriverSql
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlaysSchema
import app.lyrify.syncFile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSFileProtectionKey
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_constrained
import platform.Network.nw_path_is_equal
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_t
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIGraphicsImageRendererFormatRangeStandard
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue
import platform.posix.CLOCK_UPTIME_RAW
import platform.posix.QOS_CLASS_UTILITY
import platform.posix.clock_gettime_nsec_np
import kotlin.concurrent.Volatile
import kotlin.experimental.ExperimentalNativeApi
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.min
import kotlin.native.HiddenFromObjC
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Huddle's objects on the iPhone, built as Android's HuddleGraph builds them (app/huddle/HuddleGraph.kt), one per process
 * ([graph]), made as KJB launches. Its files are in [folder] (I2c-D3):
 * plays.db with the started-over notes, card-answers.json and huddle-photos; huddle.json, which holds the keys, and the
 * song files' book and parts (I2d) in a folder of their own that iCloud backups leave out, as Android keeps keys out of its
 * backups. The folder carries the mark: a file's would go with DataStore's next write, which puts a new file in its place.
 * Songs received are saved into [documents], [library]'s folder. Public for :shared-ui's Huddle tab (U2h-a), never in
 * Swift's header.
 */
@HiddenFromObjC
class IosHuddleGraph(
    val folder: Path,
    documents: Path,
    library: IosLibraryGraph,
    private val settings: Flow<Settings>,
    /** The favourite songs. */
    favourites: Flow<List<SongRef>>,
    host: String,
    domain: String,
    /** The app's version, as KJB's User-Agent names it (app/Lyrify.kt's USER_AGENT). */
    version: String,
    http: HttpPort = KtorHttp(),
    /** None: no live link, as a UI test's launch has ([graph]). */
    sockets: SocketPort? = KtorSockets(),
    /** Asks iOS for time to finish in the background, told once that is up; what it answers gives the time back. */
    private val awake: (expired: () -> Unit) -> () -> Unit = ::backgroundTask,
    unlocked: UnlockedFiles = UnlockedFiles(),
    /** Tells the phone's network as it is and at each change, on the main queue, till what it answers is called. */
    private val paths: (heard: (nw_path_t) -> Unit) -> () -> Unit = ::pathMonitor,
    /** Sound keeps KJB running, the player's or a paused Camp's hold, so song files go on behind it (F-22). [graph] gives the process's graph [sounding]; given none, it stays false. */
    internal val playing: StateFlow<Boolean> = MutableStateFlow(false),
    /** The player's plays without a book's, in its order: the process's are [played]. */
    private val events: ReceiveChannel<PlayEvent> = Channel(),
    private val picture: (SongPicture) -> CoverFound<ByteArray>? = SongPicture::read,
    /** The player's queues and the playlists, whose songs stay ([SongFiles.resume]); null, as given none, when they can't be read: then no song goes. */
    queues: Flow<QueueBook?> = flowOf(null),
    playlists: Flow<PlaylistsState?> = flowOf(null),
    updateLists: suspend ((PlaylistsState) -> PlaylistsState) -> Boolean = { false },
) {
    private val log = phoneLog
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> log("background work failed: ${e::class.simpleName}") })
    private val keys = keysIn(folder).also { dir ->
        FileSystem.SYSTEM.createDirectories(dir)
        if (!NSURL.fileURLWithPath(dir.toString()).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)) log("huddle: keys folder not left out of backups")
    }
    private val userAgent = "KJB/$version ( $REPOSITORY )"

    /** Your photo and friends' (4.3, av1) in huddle-photos, read off the main thread as it is made. */
    val photos: HuddlePhotos = OkioHuddlePhotos(FileSystem.SYSTEM, folder / "huddle-photos", log = log).also { made -> scope.launch { made.load() } }

    private val plays = DriverSql(BundledSQLiteDriver(), (folder / PlaysSchema.NAME).toString(), FileSystem.SYSTEM, noteDir = folder, log = log)

    /** Huddle's history in plays.db; one that is no database is kept aside first (DriverSql), its note in [folder]. */
    val history = SqlHuddleLog(plays, log = log)

    /** The server's clock, as its answers say it. */
    private val time = ServerTime(::sinceBootNanos)

    /** The live link from its opening on, till its close is done or it is dropped: once open, the server sends this phone no wake-up. */
    internal val link = MutableStateFlow<SocketLink?>(null)

    /** With no linger: iOS stops KJB before a minute is over, and the server would still take it for watching. */
    internal val socket = sockets?.let { HuddleSocket("wss://$host/ws", userAgent, scope, followed(it), clock = ::now, ticks = ::sinceBootNanos, log = log, jitter = Random::nextDouble, times = SocketTimes(lingerMs = 0), time = time) }

    /** The hosts KJB reads invite links of, as Android's HuddleGraph.hosts. */
    val hosts: List<String> = listOf(host, domain)

    private val client = HuddleClient(host, userAgent, http, ::now, ::sinceBootNanos, log, time)

    /** The Camp friends may join, named in each now: none till [camp] is made below. */
    @Volatile
    private var openCamp: () -> String? = { null }

    val huddle = Huddle(
        OkioHuddleFiles(FileSystem.SYSTEM, keys / "huddle.json", keys, scope, ::now, ::syncFile, log),
        client,
        host,
        hosts,
        ::now,
        SecureRandom(),
        scope,
        history,
        log,
        socket,
        openCamp = { openCamp() },
        photos = photos,
        // One claiming over 1024 px a side opens here, yet :shared-ui's NowCover.picture draws none, so its face keeps its letter.
        opens = { cover -> cover.jpeg.isNotEmpty() && cover.jpeg.usePinned { UIImage.imageWithData(NSData.create(bytes = it.addressOf(0), length = cover.jpeg.size.toULong())) } != null },
        // No play is counted on the iPhone yet, so no card there says "Not played yet".
        countsPlays = false,
    )

    /** KJB is in the foreground ([watch]). */
    internal val front = MutableStateFlow(false)

    /** The phone's network, for song files ([watch]). */
    internal val network = MutableStateFlow(FileNetwork.NONE)

    /** A part of a song file may begin: KJB is in front or [playing] (F-22). */
    private val open = combine(front, playing) { front, playing -> front || playing }.stateIn(scope, SharingStarted.Eagerly, false)

    /**
     * What is under way now, each with its [Share]: of song files, runs that don't only wait, parts going up, cards not posted
     * yet; a pause or a stop friends are being told of; the live link's close, and the last posts of a Camp that is over.
     */
    internal val underWay = MutableStateFlow(0)

    /** The files [camp] needs, first to last: none known till it is made below. */
    @Volatile
    private var order: () -> List<String> = { emptyList() }

    private val jobs = SongFileJobs(scope, network, open, log, order = { order() }, run = ::transfer)

    private val phone = IosPhoneFiles(folder, documents, library.source, library.repository, settings, jobs, NO_NAME, unlocked, queues, playlists, updateLists)

    /** Friends' song files, sent and received, as Android's HuddleGraph makes them; what was under way goes on. */
    val files: SongFiles = SongFiles(
        object : FileFriends {
            override suspend fun friends(): List<Friend> = huddle.state.first().friends

            override suspend fun send(friendId: String, card: Card, lyrics: CardLyrics?): Boolean {
                val id = huddle.send(friendId, card, lyrics = lyrics) ?: return false
                val share = Share().apply { take() }
                scope.launch {
                    try {
                        posted(id)
                    } finally {
                        share.end()
                    }
                }
                return true
            }

            override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer? = huddle.post(friendId, wake, make)

            override val time = this@IosHuddleGraph.time
        },
        client,
        client,
        phone,
        keys / "received",
        keys / "huddle-files.json",
        host,
        hosts,
        ::now,
        SecureRandom(),
        scope,
        log,
        fileSystem = unlocked,
    )

    /** Each song's audio hash by its path, size and change time, as Android's CampPart keeps it: a file is read once while KJB runs. */
    private val hashes = HashMap<Triple<String, Long, Long?>, String>()
    private val hashLock = SynchronizedObject()

    /** Before any save, so it takes nothing of one under way. */
    private val cleared = scope.launch { phone.clearCutShort() }

    init {
        huddle.plug(files)
        scope.launch {
            cleared.join()
            files.start()
        }
        scope.launch { settings.map { it.huddle.wifiOnly }.distinctUntilChanged().drop(1).collect(files::wifiOnlyChanged) }
    }

    /**
     * The Camp as Android's HuddleGraph makes it, with what an iPhone adds as KJB comes back from a freeze (state table F-26).
     * [scope] is a SupervisorJob, so work that fails there ends nothing of the Camp.
     */
    val camp: Camp = Camp(
        object : CampLink by campLink(huddle) {
            /** The last posts of a Camp that is over (F-13), its live link let go: under way, so iOS gives the time. */
            override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer? {
                val share = Share()
                if (camp.view.value.phase !in Camp.LIVE) share.take()
                try {
                    return huddle.post(friendId, wake, make)
                } finally {
                    share.end()
                }
            }
        },
        files,
        scope,
        // The clock that stands while the phone sleeps, and the one that counts its sleep, as the clock samples' (F-23).
        ticks = { clock_gettime_nsec_np(CLOCK_UPTIME_RAW.toUInt()).toLong() },
        bootMs = { sinceBootNanos() / 1_000_000 },
        log = log,
        keeps = { settings.first().camp.keep },
        resumeGapMs = RESUME_GAP_MS,
        dropSocket = { socket?.networkChanged() },
    )

    init {
        order = { files.sendOrder(camp.view.value.state) }
        openCamp = { camp.openCampId() }
        huddle.plug(camp)
        watchCamp(camp.view, camp.reactions, huddle.state, history, scope, RESUME_GAP_MS, { camp.gapCheck() }, ::now)
    }

    /** Null till :shared-ui's launch gives it, with the job that tells it of knocks ([show]). Main thread only. */
    private val notices = MutableStateFlow<OwnNotices?>(null)
    private var knocks: Job? = null

    /** What KJB's own notification says, null once it went. Main thread only. */
    private var said: PushNotice? = null

    /** Held by one message from its words to its notification, so the newest shows last. */
    private val saying = Mutex()

    init {
        // The server sends no notification for what KJB reads over a link it holds. In front as it is read (Android's rule)
        // or as it would show, it needs none. A Camp's end takes its invite away, as on Android.
        huddle.plug { friend, message ->
            val over = (message as? Message.CampSignal)?.takeIf { it.type == CampSignalType.END }?.campId
            val notice = if (front.value) null else noticeOf(friend, message, files.asks::value) { settings.first().huddle.openCamps }
            if (over != null || notice != null) scope.launch(Dispatchers.Main) {
                saying.withLock {
                    // A read runs on as KJB leaves the front, also before its screen is made and gives [notices].
                    val own = notices.filterNotNull().first()
                    if (notice == null) {
                        if ((said as? PushNotice.CampStarted)?.campId == over) {
                            own.inviteOver()
                            said = null
                        }
                    } else {
                        val (title, body) = own.words(notice)
                        if (!front.value) {
                            own.sent(title, body)
                            said = notice
                        }
                    }
                }
            }
        }
    }

    /** KJB is in front: its notifications go. Main thread only. */
    private fun opened() {
        said = null
        notices.value?.opened()
    }

    /**
     * KJB's own notifications go to [notices] from now, first of what a friend sent before it. Knocks are followed from here
     * too: one still unanswered is told again each time this is called. Main thread only.
     */
    fun show(notices: OwnNotices) {
        this.notices.value = notices
        if (front.value) opened()
        knocks?.cancel()
        knocks = scope.launch(Dispatchers.Main) {
            var asking = emptySet<String>()
            camp.view.map { view -> view.knocks.mapTo(HashSet()) { it.friendId } }.distinctUntilChanged().collect { now ->
                // Told at the start too, when nobody asks: one that a KJB iOS ended left behind goes.
                if (now.isEmpty()) notices.knockOver() else if (!front.value && !asking.containsAll(now)) notices.knocked()
                asking = now
            }
        }
    }

    /** The audio's hash of [song], read once per file as it is; null when it cannot be read. */
    internal suspend fun hashOf(song: Song): String? {
        val key = Triple(song.path, song.sizeBytes, song.modifiedAt)
        return synchronized(hashLock) { hashes[key] } ?: phone.hash(song.path, song.sizeBytes)?.also { synchronized(hashLock) { hashes[key] = it } }
    }

    /** The song at [path] that a Camp or a friend brought and the library has not read, while its file is there. */
    internal fun received(path: String): Song? = files.arriving.value[path]?.takeIf { fileOf(path) != null }

    /** Today's file of a [received] song: asked for at every open, as Save moves it ([SongFiles.file]). */
    internal fun fileOf(path: String): Path? = (if (path.startsWith("$SONG_FILE_SCHEME://")) files.file(path) else path)?.let(phone::fileAt)

    /** What friends are told of the plays, on the main thread ([watch]). */
    private val shared = SharedPlays({ path, at -> scope.launch { huddle.sharedSong(path, library.repository.state, favourites)?.let { (song, favourite) -> huddle.played(song, at, favourite) } } }) { path, state, positionMs, at ->
        // iOS may stop KJB soon after a pause in the background, before friends are told: held, and iOS asked, in the step
        // that tells the pause, its last sound out ([playing]) or not.
        val share = Share().takeIf { state != NowState.PLAYING }?.apply { take() }
        val telling = huddle.listening(state, positionMs, at, coverOf = { cover(library, path) }) {
            // As Android's ReceivedFiles.song: never a saved song's tags, as the library may hide it.
            huddle.sharedSong(path, library.repository.state, favourites, arriving = { if (path.startsWith("$SONG_FILE_SCHEME://")) received(path) else null }, inCamp = { camp.playingSong(path) })
        }
        if (share != null) {
            finishParts()
            scope.launch {
                try {
                    withTimeoutOrNull(TELLING_MS) { telling.join() }
                } finally {
                    share.end()
                }
            }
        }
    }

    /**
     * The library's cover of the song at [path], its own or its folder's, as friends get it: as Android's HuddleGraph.plays
     * makes it, square from its middle, at the best of [Messages.COVER_QUALITIES] within [Messages.COVER_MAX_BYTES]. Null when
     * it can't be read or drawn now: [Huddle.listening] asks again. None for a song played from a Camp's file, as on Android.
     */
    internal fun cover(library: IosLibraryGraph, path: String): CoverFound<ByteArray>? {
        if (path.startsWith("$SONG_FILE_SCHEME://")) return CoverFound.NoArt
        return when (val found = SongPicture.of(path, library.source.fileOf(SongRef(path)), null)?.let(picture)) {
            is CoverFound.Own -> friendsCover(found.cover)
            else -> found
        }
    }

    /** Firebase over KJBApp.swift, and this phone's wake-up address over that, once KJB's launch handed it over ([keepAddress]). */
    @Volatile
    private var tokens: SwiftTokens? = null

    @Volatile
    internal var address: PushAddress? = null
        private set

    /** Left in iCloud backups, as the settings are: no key in it. */
    internal val answers = OkioCardAnswers(FileSystem.SYSTEM, folder / "datastore" / "card-answers.json", folder, scope, ::now, ::syncFile, log)

    /** [yes] to "Is this the song?" for a friend's [song] and the copy at [path], kept for good ([CardAnswer]), as Android's Downloads.answer. */
    fun answer(song: CardSong, path: String, yes: Boolean) {
        scope.launch { answers.answered(song, path, yes) }
    }

    /** The library's matcher for friends' songs, as Android's HuddleGraph.matcher; null till the library is read. */
    val matcher: StateFlow<CardMatcher?> by lazy {
        cardMatchers(library.repository.state, answers.kept.map { emptyList<Pair<CardSong, String>>() to it }, files.incoming.map { it.values.toList() }).onEach { files.lookAgain() }.stateIn(scope, SharingStarted.Eagerly, null)
    }

    /**
     * Whether the phone's network is Wi-Fi or another unmetered one, as Android's: never cellular, a personal hotspot, or
     * one in Low Data Mode, the iPhone's word for a network to treat as metered. False until the phone tells ([watch]).
     */
    val unmetered: StateFlow<Boolean> = network.map { it == FileNetwork.WIFI }.stateIn(scope, SharingStarted.Eagerly, false)

    /** Ends [paths]; null till [watch] began it. */
    private var networks: (() -> Unit)? = null
    private var observers = emptyList<NSObjectProtocol>()

    /** Gives back the background time [finishParts] asked for; [usedUp] once that ran out with nothing playing, null while it may ask. Main queue only. */
    private var finishing: (() -> Unit)? = null

    /** [finishing] once iOS's time is up: no more is asked for till KJB is in front, all is done or music plays. */
    private val usedUp: () -> Unit = {}

    /** Its work and its front rule stopped, then plays.db closed: for tests, as the process's graph lives as long as KJB. */
    suspend fun close() {
        // Queued after watch's block, so a front rule not yet installed is still taken down.
        dispatch_async(dispatch_get_main_queue()) {
            observers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
            networks?.invoke()
            finishing?.invoke()
            // A [finishParts] still queued asks for no more.
            finishing = {}
        }
        scope.coroutineContext.job.cancelAndJoin()
        plays.close()
    }

    /** This phone's wake-up address kept over [firebase], which is asked for nothing before there is a friend ([PushAddress]). */
    fun keepAddress(firebase: SwiftFirebase) {
        val tokens = SwiftTokens(firebase).also { this.tokens = it }
        val address = PushAddress(huddle, tokens, scope, log).also { this.address = it }
        scope.launch { address.keep() }
    }

    /** What the notification extension reads kept in [keys] as the friends and settings change ([keepNotifyKeys]). */
    fun keepNotify(keys: NotifyKeys) {
        scope.launch { keepNotifyKeys(huddle.state, settings.map { it.huddle }, keys, log) }
    }

    /** [token], told by Firebase itself, if it counts ([SwiftTokens.telling]). */
    fun told(token: String) {
        address?.newToken(token, counts = tokens?.telling() ?: return)
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()

    /** [port] with its newest link kept in [link]. */
    private fun followed(port: SocketPort) = SocketPort { url, headers, subprotocol, events ->
        Followed(events).also {
            link.value = it
            it.own = port.open(url, headers, subprotocol, it)
        }
    }

    /** The port's [own] link, told as this one: a cancel tells nothing, and its events may come before [own] is known. */
    private inner class Followed(private val events: SocketEvents) : SocketLink, SocketEvents {
        lateinit var own: SocketLink

        override fun send(text: String): Boolean = own.send(text)

        override fun close(code: Int) = own.close(code)

        override fun cancel() {
            link.compareAndSet(this, null)
            own.cancel()
        }

        override fun opened(link: SocketLink) = events.opened(this)

        override fun text(link: SocketLink, text: String) = events.text(this, text)

        override fun closing(link: SocketLink, code: Int, reason: String) {
            this@IosHuddleGraph.link.compareAndSet(this, null)
            events.closing(this, code, reason)
        }

        override fun failed(link: SocketLink, status: Int?, retryAfter: String?) {
            this@IosHuddleGraph.link.compareAndSet(this, null)
            events.failed(this, status, retryAfter)
        }
    }

    /** One count of [underWay], taken and given back once however often it is asked to. */
    private inner class Share {
        private val lock = SynchronizedObject()
        private var held = false

        fun take() = synchronized(lock) {
            if (!held) underWay.update { it + 1 }
            held = true
        }

        fun end() = synchronized(lock) {
            if (held) underWay.update { it - 1 }
            held = false
        }

        /** Taken once KJB is in front or [playing], both read where [finishParts] reads them: nothing begins after it has looked. */
        suspend fun begin() {
            while (!withContext(Dispatchers.Main) { (front.value || playing.value).also { if (it) take() } }) {
                combine(front, playing) { front, playing -> front || playing }.first { it }
            }
        }
    }

    /** A song file's run in its [turn], under way but for the time it only waits: for a place, an answer, or its next part to begin. */
    private inner class Run(private val turn: FileTurn) : FileTurn {
        val own = Share()
        private val lock = SynchronizedObject()

        /** Its parts not begun yet: with one of them, only the parts going up are under way. Under [lock]. */
        private var waiting = 0

        private fun wait(more: Int) = synchronized(lock) {
            waiting += more
            if (waiting > 0) own.end() else own.take()
        }

        override fun leave() {
            own.end()
            turn.leave()
        }

        override suspend fun take() {
            try {
                turn.take()
                own.begin()
            } finally {
                // Cancelled as a Camp needs the song, the run goes on: under way too.
                own.take()
            }
        }

        override suspend fun <T> part(work: suspend () -> T): T {
            val share = Share()
            try {
                wait(1)
                try {
                    share.begin()
                } finally {
                    wait(-1)
                }
                return work()
            } finally {
                share.end()
            }
        }
    }

    /**
     * One run of a song file, with what ends it (an upload's done and card, a download's save) under way too. A download stops
     * [between] its parts while none may begin, but not after the last; an upload's wait on their own ([Run.part]).
     */
    private suspend fun transfer(fileId: String, sending: Boolean, turn: FileTurn, between: suspend () -> Unit): FileStep {
        cleared.join()
        val run = Run(turn)
        try {
            run.own.begin()
            return if (sending) {
                files.upload(fileId, run)
            } else {
                files.receive(fileId, run) { got, records ->
                    if (got < records) {
                        run.own.end()
                        between()
                        run.own.begin()
                    }
                }
            }
        } finally {
            run.own.end()
        }
    }

    /**
     * Back once the card [id] is posted, its hold ended as KJB leaves the front: iOS may stop KJB before it is over. One the
     * server did not answer goes again every [CARD_AGAIN_MS] behind the front; in front or [playing] Huddle's own tries send
     * it. One it refused (the friend's mailbox is full) stays in the outbox for KJB's next sync, as on Android.
     */
    private suspend fun posted(id: String) {
        while (true) {
            combine(huddle.state, front, playing) { state, front, playing -> !(front || playing) || state.outbox.none { it.id == id } }.first { it }
            if (huddle.sendNow(id)) return
            delay(CARD_AGAIN_MS)
        }
    }

    /**
     * The live link let go behind the front closes (F-10): under way till that is done, [LINK_CLOSE_MS] at most, so friends'
     * cards wake this phone again. One not closed by then, perhaps still opening, is dropped, so none ends open there. Main
     * queue only.
     */
    private fun closeLink() {
        val closing = link.value
        if (front.value || closing == null) return
        val share = Share().apply { take() }
        scope.launch {
            try {
                withTimeoutOrNull(LINK_CLOSE_MS) { link.first { it !== closing } }
                if (link.value === closing && socket?.held?.value == false) closing.cancel()
            } finally {
                share.end()
            }
        }
    }

    /**
     * What is [underWay] is finished in the background (F-22), as KJB leaves the front, the music stops or a pause is told
     * ([shared]): iOS gives the time for it till the last is done, or till its time is up, once each time; music that starts
     * meanwhile ends none of it. Once music plays after a time that is up, the next pause asks anew. Main queue only.
     */
    private fun finishParts() {
        if (front.value || underWay.value == 0 || playing.value && finishing === usedUp) {
            finishing?.invoke()
            finishing = null
        } else if (finishing == null && !playing.value) {
            var end = {}
            end = awake {
                end()
                finishing = usedUp.takeUnless { playing.value }
            }
            finishing = end
        }
    }

    /**
     * Android's front rule (I2c-D7): Huddle syncs while KJB is in the foreground, as from Android's ON_START to ON_STOP, from
     * now when it is ([started]), song files go on with it, those that waited at once, and each time it comes back the wake-up
     * address is checked; and its live link hears each new network the phone moves to, as Android's onAvailable tells it, and
     * [network] with it. On the main queue, where UIKit is read.
     */
    private fun watch(started: () -> Boolean) = dispatch_async(dispatch_get_main_queue()) {
        var sync: Job? = null
        val center = NSNotificationCenter.defaultCenter
        observers = listOf(
            center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ ->
                sync = sync ?: huddle.syncWhileInFront()
                front.value = true
                opened()
                finishParts()
                scope.launch { files.resume() }
                scope.launch { address?.check() }
            },
            center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
                sync?.cancel()
                sync = null
                front.value = false
                // Here, not as the flows tell it: iOS may stop KJB soon after this returns.
                if (camp.view.value.phase !in Camp.LIVE) closeLink()
                finishParts()
            },
        )
        if (started()) {
            sync = huddle.syncWhileInFront()
            front.value = true
            opened()
        }
        // Both here and at once, as [front] above: the player gives its own time back soon after a pause (SlotEngine.restInMs),
        // however busy the other threads are.
        scope.launch(Dispatchers.Main.immediate) { playing.collect { finishParts() } }
        scope.launch(Dispatchers.Main.immediate) { for (event in events) shared.onEvent(event) }
        // A Camp behind the front held it, till it was over or KJB went to sleep, in a call or silent.
        scope.launch(Dispatchers.Main.immediate) {
            socket?.held?.collect { held ->
                if (!held) closeLink()
                finishParts()
            }
        }
        scope.launch {
            // Each change, not only a new answer: the last part may end, or begin and end, before this has seen KJB leave the front.
            combine(front, playing, underWay) { _, _, _ -> }.collect { dispatch_async(dispatch_get_main_queue()) { finishParts() } }
        }
        var last: nw_path_t = null
        networks = paths { path ->
            network.value = when {
                nw_path_get_status(path) != nw_path_status_satisfied -> FileNetwork.NONE
                nw_path_is_expensive(path) || nw_path_is_constrained(path) -> FileNetwork.METERED
                else -> FileNetwork.WIFI
            }
            // Not the first path, the one KJB started on, nor a lost or unchanged one.
            if (last != null && nw_path_get_status(path) == nw_path_status_satisfied && !nw_path_is_equal(path, last)) {
                socket?.networkChanged()
                camp.networkChanged()
            }
            last = path
        }
    }

    companion object {
        private val lock = SynchronizedObject()

        /** The process's graph, made at KJB's launch ([graph]). */
        internal var made: IosHuddleGraph? = null

        /**
         * [playing] of the process's graph, set by IosPlayerGraph on the main thread. Not in the graph, so a Play or a stop is
         * told at once: it makes no graph and waits for none.
         */
        internal val sounding = MutableStateFlow(false)

        /** The process's player's queues, once the main thread gave its graph: no later read of them waits for that thread. */
        @Volatile
        private var playerQueues: Flow<QueueBook?>? = null

        /** The process's player's plays, told by IosPlayerGraph as [sounding] is: kept here till the graph is made and hears them. */
        internal val played = Channel<PlayEvent>(Channel.UNLIMITED)

        /**
         * The process's graph over Application Support's KJB folder ([kjbFolder]) and the host in Info.plist (I2c-D4), and its
         * front rule; what makes it is read only then. A debug build launched with [OFFLINE] in its
         * [arguments] (the UI tests) sends nothing and has no live link, over the test's own folder ([launchFolder]); a
         * release build ignores it, and nothing changes the host.
         */
        @OptIn(ExperimentalNativeApi::class)
        fun graph(
            folder: () -> Path = ::kjbFolder,
            plist: (String) -> String? = { NSBundle.mainBundle.objectForInfoDictionaryKey(it) as? String },
            http: () -> HttpPort = ::KtorHttp,
            documents: (home: Path) -> Path = { home -> IosLibraryGraph.documents(home) },
            library: (documents: Path) -> IosLibraryGraph = { documents -> IosLibraryGraph.graph { documents } },
            settings: () -> Flow<Settings> = { IosSettings.store().settings },
            favourites: () -> Flow<List<SongRef>> = { IosPlaylists.store().songs },
            arguments: () -> List<String> = { NSProcessInfo.processInfo.arguments.filterIsInstance<String>() },
            debug: Boolean = kotlin.native.Platform.isDebugBinary,
            sockets: () -> SocketPort = { KtorSockets() },
            awake: (expired: () -> Unit) -> () -> Unit = ::backgroundTask,
            paths: (heard: (nw_path_t) -> Unit) -> () -> Unit = ::pathMonitor,
            picture: (SongPicture) -> CoverFound<ByteArray>? = SongPicture::read,
            queues: Flow<QueueBook?> = flow { emitAll(playerQueues ?: withContext(Dispatchers.Main) { IosPlayerGraph.graph.core.read }.also { playerQueues = it }) },
            playlists: Flow<PlaylistsState?> = flow { emitAll(IosPlaylists.store().state.map { it.takeIf(PlaylistsState::readable) }) },
            updateLists: suspend ((PlaylistsState) -> PlaylistsState) -> Boolean = { IosPlaylists.store().update(it) },
            started: () -> Boolean = { UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground },
        ): IosHuddleGraph = synchronized(lock) {
            made ?: run {
                val offline = offlineFolder(arguments(), debug)
                // Before any song: a test binary has no Info.plist of KJB's, so one that names no folder ends here.
                val host = info(plist, "KJBHuddleHost", HUDDLE_HOST)
                val home = offline ?: folder()
                val songs = documents(home)
                IosHuddleGraph(
                    home,
                    songs,
                    library(songs),
                    settings(),
                    favourites(),
                    host,
                    info(plist, "KJBHuddleDomain", HUDDLE_DOMAIN),
                    info(plist, "CFBundleShortVersionString", ""),
                    if (offline != null) NoNetwork else http(),
                    if (offline != null) null else sockets(),
                    awake = awake,
                    paths = paths,
                    playing = sounding,
                    events = played,
                    picture = picture,
                    queues = queues,
                    playlists = playlists,
                    updateLists = updateLists,
                )
            }.also { graph ->
                made = graph
                graph.watch(started)
            }
        }

        /**
         * The process's graph let go ([close]), so the next [graph] makes it again: for tests, as IosSettings.close. Let go
         * only once closed, so no new graph opens its plays.db while the old one still has it open.
         */
        suspend fun close() {
            val old = synchronized(lock) { made } ?: return
            old.close()
            synchronized(lock) { if (made === old) made = null }
        }

        /**
         * KJB's folder for this launch, its settings', its Huddle's, its queues' and its books': Application Support's
         * ([kjbFolder]), or the UI tests' own ([offlineFolder]).
         */
        @OptIn(ExperimentalNativeApi::class)
        fun launchFolder(
            arguments: List<String> = NSProcessInfo.processInfo.arguments.filterIsInstance<String>(),
            debug: Boolean = kotlin.native.Platform.isDebugBinary,
        ): Path = offlineFolder(arguments, debug) ?: kjbFolder()

        /**
         * A debug build launched with [OFFLINE] (the UI tests): a folder under the temporary one named by the argument after
         * it, so a test's launches share it and the next test starts clean; without a name, one for the process. Null for
         * any other launch.
         */
        private fun offlineFolder(arguments: List<String>, debug: Boolean): Path? {
            val at = arguments.indexOf(OFFLINE).takeIf { debug && it >= 0 } ?: return null
            val name = arguments.getOrNull(at + 1)?.takeIf { it.matches(FOLDER_NAME) } ?: unnamed
            return FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-offline-$name"
        }

        private val unnamed by lazy { Random.nextLong().toULong().toString() }

        private val FOLDER_NAME = Regex("[A-Za-z0-9-]{1,64}")

        /** Huddle's own folder in KJB's [folder]: huddle.json, its copies and its started-over note. */
        internal fun keysIn(folder: Path): Path = folder / "huddle"

        /** Application Support's KJB folder, where the iPhone keeps what Android keeps in its app files (I2c-D3). */
        fun kjbFolder(): Path = checkNotNull(NSFileManager.defaultManager.URLForDirectory(NSApplicationSupportDirectory, NSUserDomainMask, null, true, null)?.path).toPath() / "KJB"

        /** Info.plist's [key]; a build without it, or with it blank, fails in debug and goes to Android's [fallback] in release. */
        @OptIn(ExperimentalNativeApi::class)
        private fun info(read: (String) -> String?, key: String, fallback: String): String = read(key)?.takeIf(String::isNotBlank) ?: fallback.also {
            check(!kotlin.native.Platform.isDebugBinary) { "Info.plist has no $key" }
        }

        /** Android's (app/build.gradle.kts liveHuddleHost, liveHuddleDomain and kjbRepo in the root build). */
        private const val HUDDLE_HOST = "kjb-huddle.up.railway.app"

        /** The UI tests' launch argument (iosApp/UITests), with their folder's name after it: offline, in a debug build only. */
        const val OFFLINE = "-KJBHuddleOffline"
        private const val HUDDLE_DOMAIN = "huddle.kjb.mostafade.com"
        private const val REPOSITORY = "https://github.com/Mostafa-DE/KJB"

        /** Android's huddle_file_name. */
        private const val NO_NAME = "Song from a friend"
        private const val RESUME_GAP_MS: Long = 5_000
        private const val CARD_AGAIN_MS: Long = 2_000
        private const val LINK_CLOSE_MS: Long = 3_000

        /** How long a pause no friend can be told of (no network) is tried in the background: iOS gives about 30 s. */
        internal const val TELLING_MS: Long = 25_000
    }
}

/**
 * KJB's own notifications while it is not in front ([IosHuddleGraph.show]): iOS's (:shared-ui's IosNotices), a list in tests.
 * Main thread only.
 */
@HiddenFromObjC
interface OwnNotices {
    /** The title and text of [notice], as Android's. */
    suspend fun words(notice: PushNotice): Pair<String, String>

    /** A friend's card, invite or ask came: its own notification, in the place of the one before and of the server's. */
    fun sent(title: String, body: String)

    /** The Camp whose invite shows ended. */
    fun inviteOver()

    /** A friend asks to join this phone's Camp ([CampView.knocks]). */
    fun knocked()

    /** Nobody asks any more. */
    fun knockOver()

    /** KJB is in front: none stays, the server's neither. */
    fun opened()
}

/**
 * The file system song files' book, parts and maps are made in: each file marked as it is made ([mark]), still empty, to be
 * read and written while the phone is locked, from its first unlock after a restart on. That is iOS's default, said by name.
 */
@HiddenFromObjC
class UnlockedFiles(private val mark: (Path) -> Unit = ::readableLocked) : ForwardingFileSystem(FileSystem.SYSTEM) {
    override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle = super.openReadWrite(file, mustCreate, mustExist).also { mark(file) }

    override fun sink(file: Path, mustCreate: Boolean): Sink = super.sink(file, mustCreate).also { mark(file) }
}

private fun readableLocked(file: Path) {
    if (!NSFileManager.defaultManager.setAttributes(mapOf<Any?, Any?>(NSFileProtectionKey to NSFileProtectionCompleteUntilFirstUserAuthentication), file.toString(), null)) phoneLog("song file: its protection not set")
}

/** The phone's own network paths, watched while what it answers is held. */
internal fun pathMonitor(heard: (nw_path_t) -> Unit): () -> Unit {
    val monitor = nw_path_monitor_create()
    nw_path_monitor_set_update_handler(monitor, heard)
    nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
    nw_path_monitor_start(monitor)
    return { nw_path_monitor_cancel(monitor) }
}

/** UIApplication's background task; nothing to give back when iOS has no time to give. */
private fun backgroundTask(expired: () -> Unit): () -> Unit {
    val task = UIApplication.sharedApplication.beginBackgroundTaskWithName("Huddle", expired)
    return { if (task != UIBackgroundTaskInvalid) UIApplication.sharedApplication.endBackgroundTask(task) }
}

/**
 * Huddle started as KJB launches (KJBApp.swift), off the main thread as Android's MainActivity starts its graph. Swift's
 * [firebase] starts only once there is a friend; [keys] is written at each launch ([IosHuddleGraph.keepNotify]).
 */
fun startHuddle(firebase: SwiftFirebase, keys: NotifyKeys) {
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)) {
        val graph = IosHuddleGraph.graph()
        graph.keepNotify(keys)
        graph.keepAddress(firebase)
    }
}

/**
 * This phone's wake-up address, Firebase Messaging's registration token, as Firebase tells it by itself (KJBApp.swift). Its
 * null comes after each delete, which KJB asked for itself: it changes nothing.
 */
fun pushToken(token: String?) {
    if (token != null) IosHuddleGraph.graph().told(token)
}

/**
 * [own], a song's cover, square from its middle, at most [Messages.COVER_PX] wide and never enlarged, as a JPEG within
 * [Messages.COVER_MAX_BYTES]. None when no quality fits or its header claims over [COVER_PIXELS_MAX]; null when it could not
 * be drawn.
 */
internal fun friendsCover(own: ByteArray): CoverFound<ByteArray>? = autoreleasepool {
    var over = false
    val scaled = scaledIn(own, turned = true) { shorter, longer ->
        over = shorter.toLong() * longer > COVER_PIXELS_MAX
        // Rounded up: the shorter side has all the square needs.
        if (over) null else ((longer.toLong() * min(shorter, Messages.COVER_PX) + shorter - 1) / shorter).toInt()
    } ?: return@autoreleasepool if (over) CoverFound.NoArt else null
    val cover = UIImage.imageWithCGImage(scaled)
    CGImageRelease(scaled)
    val (width, height) = cover.size.useContents { width to height }
    val side = minOf(width, height, Messages.COVER_PX.toDouble())
    val format = UIGraphicsImageRendererFormat().apply {
        scale = 1.0
        opaque = true
        preferredRange = UIGraphicsImageRendererFormatRangeStandard
    }
    val square = UIGraphicsImageRenderer(CGSizeMake(side, side), format).imageWithActions { cover.drawInRect(CGRectMake((side - width) / 2, (side - height) / 2, width, height)) }
    Messages.COVER_QUALITIES.firstNotNullOfOrNull { quality ->
        val jpeg = UIImageJPEGRepresentation(square, quality / 100.0) ?: return@autoreleasepool null
        jpeg.takeIf { it.length.toInt() in 1..Messages.COVER_MAX_BYTES }?.let { it.bytes?.readBytes(it.length.toInt()) }
    }?.let { CoverFound.Own(it) } ?: CoverFound.NoArt
}

/** A UI test's network: every request goes nowhere. */
private object NoNetwork : HttpPort {
    override suspend fun exchange(request: HttpRequest): HttpAnswer = HttpAnswer.Unsent
}
