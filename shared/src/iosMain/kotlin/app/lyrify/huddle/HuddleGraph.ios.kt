@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, ExperimentalObjCRefinement::class)

package app.lyrify.huddle

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.lyrify.SecureRandom
import app.lyrify.library.SongRef
import app.lyrify.phoneLog
import app.lyrify.sinceBootNanos
import app.lyrify.stats.DriverSql
import app.lyrify.stats.PlaysSchema
import app.lyrify.syncFile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.onSuccess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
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
import platform.Network.nw_path_monitor_t
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_t
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIImage
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue
import platform.posix.QOS_CLASS_UTILITY
import kotlin.experimental.ExperimentalNativeApi
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Huddle's objects on the iPhone, built as Android's HuddleGraph builds them (app/huddle/HuddleGraph.kt), one per process
 * ([graph]), made as KJB launches: an idle Camp ([camp]) and no song files yet (design I2c-D1); Android's SharedPlays and
 * matcher come with the items that bring plays and the library. Its files are in [folder] (I2c-D3): plays.db with the
 * started-over notes, card-answers.json and huddle-photos; huddle.json, which holds the keys, in a folder of its own that
 * iCloud backups leave out, as Android keeps keys out of its backups. The folder carries the mark: a file's would go with
 * DataStore's next write, which puts a new file in its place. Public for :shared-ui's Huddle tab (U2h-a), never in Swift's
 * header.
 */
@HiddenFromObjC
class IosHuddleGraph(
    val folder: Path,
    host: String,
    domain: String,
    /** The app's version, as KJB's User-Agent names it (app/Lyrify.kt's USER_AGENT). */
    version: String,
    http: HttpPort = KtorHttp(),
    /** None: no live link, as a UI test's launch has ([graph]). */
    sockets: SocketPort? = KtorSockets(),
    /** Android's HuddlePush.RETRY_MS: the first wait before a push token huddle.json could not keep is tried again. */
    retryMs: Long = RETRY_MS,
) {
    private val log = phoneLog
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> log("background work failed: ${e::class.simpleName}") })
    private val keys = (folder / "huddle").also { dir ->
        FileSystem.SYSTEM.createDirectories(dir)
        if (!NSURL.fileURLWithPath(dir.toString()).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)) log("huddle: keys folder not left out of backups")
    }
    private val userAgent = "KJB/$version ( $REPOSITORY )"

    /** Your photo and friends' (4.3, av1) in huddle-photos, read off the main thread as it is made. */
    val photos: HuddlePhotos = OkioHuddlePhotos(FileSystem.SYSTEM, folder / "huddle-photos", log = log).also { made -> scope.launch { made.load() } }

    private val plays = DriverSql(BundledSQLiteDriver(), (folder / PlaysSchema.NAME).toString(), FileSystem.SYSTEM, noteDir = folder, log = log)

    /** Huddle's history in plays.db; one that is no database is kept aside first (DriverSql), its note in [folder]. */
    val history = SqlHuddleLog(plays, log = log)

    internal val socket = sockets?.let { HuddleSocket("wss://$host/ws", userAgent, scope, it, clock = ::now, ticks = ::sinceBootNanos, log = log, jitter = Random::nextDouble) }

    /** The hosts KJB reads invite links of, as Android's HuddleGraph.hosts. */
    val hosts: List<String> = listOf(host, domain)

    val huddle = Huddle(
        OkioHuddleFiles(FileSystem.SYSTEM, keys / "huddle.json", keys, scope, ::now, ::syncFile, log),
        HuddleClient(host, userAgent, http, ::now, ::sinceBootNanos, log),
        host,
        hosts,
        ::now,
        SecureRandom(),
        scope,
        history,
        log,
        socket,
        photos = photos,
        // One claiming over 1024 px a side opens here, yet :shared-ui's NowCover.picture draws none, so its face keeps its letter.
        opens = { cover -> cover.jpeg.isNotEmpty() && cover.jpeg.usePinned { UIImage.imageWithData(NSData.create(bytes = it.addressOf(0), length = cover.jpeg.size.toULong())) } != null },
    )

    /**
     * The Camp the screens read until I2d's song files (U2h-b): never plugged into [huddle], so no Camp message reaches it
     * and it stays idle, offering no invite to join. Its log is [history], as Android's.
     */
    val camp = Camp(campLink(huddle), NoCampFiles, scope, ticks = ::sinceBootNanos, bootMs = { sinceBootNanos() / 1_000_000 }, log = log)

    /** Firebase's tokens ([pushToken]), written by one writer ([writeTokens]); empty until one comes, so a launch writes none. */
    val tokens = Channel<String?>(Channel.CONFLATED).also { tokens -> scope.launch { writeTokens(tokens, retryMs, log, huddle::setPush) } }

    /** Left in iCloud backups, as the settings are: no key in it. */
    internal val answers = OkioCardAnswers(FileSystem.SYSTEM, folder / "datastore" / "card-answers.json", folder, scope, ::now, ::syncFile, log)

    /** [yes] to "Is this the song?" for a friend's [song] and the copy at [path], kept for good ([CardAnswer]), as Android's Downloads.answer. */
    fun answer(song: CardSong, path: String, yes: Boolean) {
        scope.launch { answers.answered(song, path, yes) }
    }

    private val _unmetered = MutableStateFlow(false)

    /**
     * Whether the phone's network is Wi-Fi or another unmetered one, as Android's: never cellular, a personal hotspot, or
     * one in Low Data Mode, the iPhone's word for a network to treat as metered. False until the phone tells ([watch]).
     */
    val unmetered: StateFlow<Boolean> = _unmetered.asStateFlow()

    /** Held so the phone keeps telling it each network change. */
    private var networks: nw_path_monitor_t = null
    private var observers = emptyList<NSObjectProtocol>()

    /** Its work and its front rule stopped, then plays.db closed: for tests, as the process's graph lives as long as KJB. */
    suspend fun close() {
        // Queued after watch's block, so a front rule not yet installed is still taken down.
        dispatch_async(dispatch_get_main_queue()) {
            observers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
            networks?.let(::nw_path_monitor_cancel)
        }
        scope.coroutineContext.job.cancelAndJoin()
        plays.close()
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()

    /**
     * Android's front rule (I2c-D7): Huddle syncs while KJB is in the foreground, as from Android's ON_START to ON_STOP, from
     * now when it is ([started]); and its live link hears each new network the phone moves to, as Android's onAvailable
     * tells it, and [unmetered] with it. On the main queue, where UIKit is read.
     */
    private fun watch(started: () -> Boolean) = dispatch_async(dispatch_get_main_queue()) {
        var front: Job? = null
        val center = NSNotificationCenter.defaultCenter
        observers = listOf(
            center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ -> front = front ?: huddle.syncWhileInFront() },
            center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
                front?.cancel()
                front = null
            },
        )
        if (started()) front = huddle.syncWhileInFront()
        var last: nw_path_t = null
        networks = nw_path_monitor_create().also { monitor ->
            nw_path_monitor_set_update_handler(monitor) { path ->
                val online = nw_path_get_status(path) == nw_path_status_satisfied
                _unmetered.value = online && !nw_path_is_expensive(path) && !nw_path_is_constrained(path)
                // Not the first path, the one KJB started on, nor a lost or unchanged one.
                if (last != null && online && !nw_path_is_equal(path, last)) socket?.networkChanged()
                last = path
            }
            nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
            nw_path_monitor_start(monitor)
        }
    }

    companion object {
        private val lock = SynchronizedObject()

        /** The process's graph, made at KJB's launch ([graph]). */
        internal var made: IosHuddleGraph? = null

        /**
         * The process's graph over Application Support's KJB folder ([kjbFolder]) and the host in Info.plist (I2c-D4), and its
         * front rule; [folder] and [http] are read only when it is made. A debug build launched with [OFFLINE] in its
         * [arguments] (the UI tests) sends nothing and has no live link, over the test's own folder ([launchFolder]); a
         * release build ignores it, and nothing changes the host.
         */
        @OptIn(ExperimentalNativeApi::class)
        fun graph(
            folder: () -> Path = ::kjbFolder,
            plist: (String) -> String? = { NSBundle.mainBundle.objectForInfoDictionaryKey(it) as? String },
            http: () -> HttpPort = ::KtorHttp,
            arguments: () -> List<String> = { NSProcessInfo.processInfo.arguments.filterIsInstance<String>() },
            debug: Boolean = kotlin.native.Platform.isDebugBinary,
            started: () -> Boolean = { UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground },
        ): IosHuddleGraph = synchronized(lock) {
            made ?: run {
                val offline = offlineFolder(arguments(), debug)
                IosHuddleGraph(
                    offline ?: folder(),
                    info(plist, "KJBHuddleHost", HUDDLE_HOST),
                    info(plist, "KJBHuddleDomain", HUDDLE_DOMAIN),
                    info(plist, "CFBundleShortVersionString", ""),
                    if (offline != null) NoNetwork else http(),
                    if (offline != null) null else KtorSockets(),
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
         * Firebase's [tokens] written ([write], [Huddle.setPush]) one at a time, so the last wins: the newest waits while one
         * is written. One huddle.json could not keep is tried again as Android's HuddlePush.newToken tries, after
         * [firstWaitMs], then twice as long each time up to an hour, at once with a newer token; kept or not, as the iPhone
         * has no keepAddress yet (I5).
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        internal suspend fun writeTokens(tokens: ReceiveChannel<String?>, firstWaitMs: Long, log: (String) -> Unit, write: suspend (String?) -> Boolean) {
            for (heard in tokens) {
                var token = heard
                var wait = firstWaitMs
                try {
                    while (!write(token)) {
                        log("huddle push: wake-up address not kept (not_written), tried again later")
                        // One or the other, never both: a token that comes as the wait ends is not lost to it.
                        select<Unit> {
                            tokens.onReceiveCatching { it.onSuccess { newer -> token = newer } }
                            onTimeout(wait) {}
                        }
                        wait = (wait * 2).coerceAtMost(RETRY_MAX_MS)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // That token only, as Android's newToken launch loses it: the one writer stays for the next.
                    log("huddle push: wake-up address not written (${e::class.simpleName})")
                }
            }
        }

        /**
         * KJB's folder for this launch, its settings' and its Huddle's: Application Support's ([kjbFolder]), or the UI
         * tests' own ([offlineFolder]).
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

        /** Application Support's KJB folder, where the iPhone keeps what Android keeps in its app files (I2c-D3). */
        fun kjbFolder(): Path = checkNotNull(NSFileManager.defaultManager.URLForDirectory(NSApplicationSupportDirectory, NSUserDomainMask, null, true, null)?.path).toPath() / "KJB"

        /** Info.plist's [key]; a build without it, or with it blank, fails in debug and goes to Android's [fallback] in release. */
        @OptIn(ExperimentalNativeApi::class)
        private fun info(read: (String) -> String?, key: String, fallback: String): String = read(key)?.takeIf(String::isNotBlank) ?: fallback.also {
            check(!kotlin.native.Platform.isDebugBinary) { "Info.plist has no $key" }
        }

        /** Android's (app/build.gradle.kts huddleHost, huddleDomain and kjbRepo in the root build). */
        private const val HUDDLE_HOST = "kjb-huddle.up.railway.app"

        /** The UI tests' launch argument (iosApp/UITests), with their folder's name after it: offline, in a debug build only. */
        const val OFFLINE = "-KJBHuddleOffline"
        private const val HUDDLE_DOMAIN = "huddle.kjb.mostafade.com"
        private const val REPOSITORY = "https://github.com/Mostafa-DE/KJB"
        private const val RETRY_MS: Long = 60_000
        private const val RETRY_MAX_MS: Long = 60 * 60_000
    }
}

/** Huddle started as KJB launches (KJBApp.swift), Firebase or not, off the main thread as Android's MainActivity starts its graph. */
fun startHuddle() {
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)) { IosHuddleGraph.graph() }
}

/**
 * This phone's wake-up address, Firebase Messaging's registration token, as Swift hears it (KJBApp.swift), or null once it
 * is gone: kept in your profile and told to friends ([Huddle.setPush]) by the graph's one writer ([IosHuddleGraph.tokens]).
 */
fun pushToken(token: String?) {
    IosHuddleGraph.graph().tokens.trySend(token)
}

/** A UI test's network: every request goes nowhere. */
private object NoNetwork : HttpPort {
    override suspend fun exchange(request: HttpRequest): HttpAnswer = HttpAnswer.Unsent
}

/** No Camp song files until I2d: nothing goes, nothing comes, and no room for any. */
private object NoCampFiles : CampFiles {
    override suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean = false

    override fun uploading(hash: String): Boolean = false

    override fun room(size: Long): Boolean = false

    override fun fetch(file: SongFile, how: CampFetch) = Unit

    override fun playable(hash: String): SongRef? = null

    override fun ready(hash: String, fromMs: Long, lengthMs: Long): Boolean = false

    override fun played(hash: String) = Unit

    override fun ended() = Unit
}
