@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package app.lyrify.huddle

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.lyrify.SecureRandom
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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_equal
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
import kotlin.concurrent.Volatile
import kotlin.experimental.ExperimentalNativeApi
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Huddle's objects on the iPhone, built as Android's HuddleGraph builds them (app/huddle/HuddleGraph.kt), one per process
 * ([graph]), made as KJB launches: no Camp and no song files yet (design I2c-D1); Android's SharedPlays, unmetered and
 * matcher come with the items that bring plays, Camp and song files. Its files are in [folder] (I2c-D3): plays.db with the
 * started-over notes, and huddle-photos; huddle.json, which holds the keys, in a folder of its own that iCloud backups
 * leave out, as Android keeps keys out of its backups. The folder carries the mark: a file's would go with DataStore's
 * next write, which puts a new file in its place.
 */
internal class IosHuddleGraph(
    val folder: Path,
    host: String,
    domain: String,
    /** The app's version, as KJB's User-Agent names it (app/Lyrify.kt's USER_AGENT). */
    version: String,
    http: HttpPort = KtorHttp(),
    sockets: SocketPort = KtorSockets(),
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

    /** Huddle's history in plays.db; one that is no database is kept aside first (DriverSql), its note in [folder]. */
    val history = SqlHuddleLog(DriverSql(BundledSQLiteDriver(), (folder / PlaysSchema.NAME).toString(), FileSystem.SYSTEM, noteDir = folder, log = log), log = log)

    internal val socket = HuddleSocket("wss://$host/ws", userAgent, scope, sockets, clock = ::now, ticks = ::sinceBootNanos, log = log, jitter = Random::nextDouble)

    val huddle = Huddle(
        OkioHuddleFiles(FileSystem.SYSTEM, keys / "huddle.json", keys, scope, ::now, ::syncFile, log),
        HuddleClient(host, userAgent, http, ::now, ::sinceBootNanos, log),
        host,
        listOf(host, domain),
        ::now,
        SecureRandom(),
        scope,
        history,
        log,
        socket,
        photos = photos,
        opens = { cover -> cover.jpeg.isNotEmpty() && cover.jpeg.usePinned { UIImage.imageWithData(NSData.create(bytes = it.addressOf(0), length = cover.jpeg.size.toULong())) } != null },
    )

    /** Firebase over KJBApp.swift, and this phone's wake-up address over that, once KJB's launch handed it over ([keepAddress]). */
    @Volatile
    private var tokens: SwiftTokens? = null

    @Volatile
    internal var address: PushAddress? = null
        private set

    /** Held so the phone keeps telling it each network change. */
    private var networks: nw_path_monitor_t = null
    private var observers = emptyList<NSObjectProtocol>()

    /** Its work and its front rule stopped: for tests, as the process's graph lives as long as KJB. */
    suspend fun close() {
        // Queued after watch's block, so a front rule not yet installed is still taken down.
        dispatch_async(dispatch_get_main_queue()) {
            observers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
            networks?.let(::nw_path_monitor_cancel)
        }
        scope.coroutineContext.job.cancelAndJoin()
    }

    /** This phone's wake-up address kept over [firebase], which is asked for nothing before there is a friend ([PushAddress]). */
    fun keepAddress(firebase: SwiftFirebase) {
        val tokens = SwiftTokens(firebase).also { this.tokens = it }
        val address = PushAddress(huddle, tokens, scope, log).also { this.address = it }
        scope.launch { address.keep() }
    }

    /** [token], told by Firebase itself, if it counts ([SwiftTokens.telling]). */
    fun told(token: String) {
        val counts = tokens?.telling() ?: return
        scope.launch {
            val state = huddle.state.first()
            if (counts(state)) address?.newToken(token, over = state)
        }
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()

    /**
     * Android's front rule (I2c-D7): Huddle syncs while KJB is in the foreground, as from Android's ON_START to ON_STOP, from
     * now when it is ([started]), and each time it comes back the wake-up address is checked; and its live link hears each
     * new network the phone moves to, as Android's onAvailable tells it. On the main queue, where UIKit is read.
     */
    private fun watch(started: () -> Boolean) = dispatch_async(dispatch_get_main_queue()) {
        var front: Job? = null
        val center = NSNotificationCenter.defaultCenter
        observers = listOf(
            center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ ->
                front = front ?: huddle.syncWhileInFront()
                scope.launch { address?.check() }
            },
            center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
                front?.cancel()
                front = null
            },
        )
        if (started()) front = huddle.syncWhileInFront()
        var last: nw_path_t = null
        networks = nw_path_monitor_create().also { monitor ->
            // Not the first path, the one KJB started on, nor a lost or unchanged one.
            nw_path_monitor_set_update_handler(monitor) { path ->
                if (last != null && nw_path_get_status(path) == nw_path_status_satisfied && !nw_path_is_equal(path, last)) socket.networkChanged()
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
         * front rule; [folder] and [http] are read only when it is made.
         */
        fun graph(
            folder: () -> Path = ::kjbFolder,
            plist: (String) -> String? = { NSBundle.mainBundle.objectForInfoDictionaryKey(it) as? String },
            http: () -> HttpPort = ::KtorHttp,
            started: () -> Boolean = { UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground },
        ): IosHuddleGraph = synchronized(lock) {
            made ?: IosHuddleGraph(folder(), info(plist, "KJBHuddleHost", HUDDLE_HOST), info(plist, "KJBHuddleDomain", HUDDLE_DOMAIN), info(plist, "CFBundleShortVersionString", ""), http()).also { graph ->
                made = graph
                graph.watch(started)
            }
        }

        /** Application Support's KJB folder, where the iPhone keeps what Android keeps in its app files (I2c-D3). */
        fun kjbFolder(): Path = checkNotNull(NSFileManager.defaultManager.URLForDirectory(NSApplicationSupportDirectory, NSUserDomainMask, null, true, null)?.path).toPath() / "KJB"

        /** Info.plist's [key]; a build without it, or with it blank, fails in debug and goes to Android's [fallback] in release. */
        @OptIn(ExperimentalNativeApi::class)
        private fun info(read: (String) -> String?, key: String, fallback: String): String = read(key)?.takeIf(String::isNotBlank) ?: fallback.also {
            check(!kotlin.native.Platform.isDebugBinary) { "Info.plist has no $key" }
        }

        /** Android's (app/build.gradle.kts huddleHost, huddleDomain and kjbRepo in the root build). */
        private const val HUDDLE_HOST = "kjb-huddle.up.railway.app"
        private const val HUDDLE_DOMAIN = "huddle.kjb.mostafade.com"
        private const val REPOSITORY = "https://github.com/Mostafa-DE/KJB"
    }
}

/**
 * Huddle started as KJB launches (KJBApp.swift), off the main thread as Android's MainActivity starts its graph. Swift's
 * [firebase] starts only once there is a friend.
 */
fun startHuddle(firebase: SwiftFirebase) {
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)) { IosHuddleGraph.graph().keepAddress(firebase) }
}

/**
 * This phone's wake-up address, Firebase Messaging's registration token, as Firebase tells it by itself (KJBApp.swift). Its
 * null comes after each delete, which KJB asked for itself: it changes nothing.
 */
fun pushToken(token: String?) {
    if (token != null) IosHuddleGraph.graph().told(token)
}
