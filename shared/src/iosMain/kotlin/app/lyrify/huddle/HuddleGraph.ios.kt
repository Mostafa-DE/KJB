@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package app.lyrify.huddle

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.lyrify.SecureRandom
import app.lyrify.sinceBootNanos
import app.lyrify.stats.DriverSql
import app.lyrify.stats.PlaysSchema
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSLog
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_monitor_t
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIImage
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.experimental.ExperimentalNativeApi
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Huddle's objects on the iPhone, built as Android's HuddleGraph builds them (app/huddle/HuddleGraph.kt), one per process
 * ([graph]): no Camp and no song files yet (design I2c-D1). Its files are in [folder] (I2c-D3): plays.db with the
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
    /** Android's HuddlePush.RETRY_MS: the first wait before a push token huddle.json could not keep is tried again. */
    retryMs: Long = RETRY_MS,
) {
    // The line as the format, no varargs: a Kotlin String through NSLog's "%@" crashed the simulator (signal 11).
    private val log: (String) -> Unit = { NSLog("KJB: ${it.replace("%", "%%")}") }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> log("background work failed: ${e::class.simpleName}") })
    private val keys = (folder / "huddle").also { dir ->
        FileSystem.SYSTEM.createDirectories(dir)
        NSURL.fileURLWithPath(dir.toString()).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
    }
    private val userAgent = "KJB/$version ( $REPOSITORY )"

    /** Your photo and friends' (4.3, av1) in huddle-photos, read off the main thread as it is made. */
    val photos: HuddlePhotos = OkioHuddlePhotos(FileSystem.SYSTEM, folder / "huddle-photos", log = log).also { made -> scope.launch { made.load() } }

    /** Huddle's history in plays.db; one that is no database is kept aside first (DriverSql), its note in [folder]. */
    val history = SqlHuddleLog(DriverSql(BundledSQLiteDriver(), (folder / PlaysSchema.NAME).toString(), FileSystem.SYSTEM, noteDir = folder, log = log), log = log)

    internal val socket = HuddleSocket("wss://$host/ws", userAgent, scope, sockets, clock = ::now, ticks = ::sinceBootNanos, log = log, jitter = Random::nextDouble)

    val huddle = Huddle(
        OkioHuddleFiles(FileSystem.SYSTEM, keys / "huddle.json", keys, scope, ::now, log),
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

    /** Firebase's tokens ([pushToken]). */
    val tokens = Channel<String?>(Channel.CONFLATED).also { tokens ->
        scope.launch {
            for (token in tokens) scope.launch { huddle.setPush(token) }
        }
    }

    /** Held so the phone keeps telling it each network change. */
    private var networks: nw_path_monitor_t = null

    /** Its work stopped: for tests, as the process's graph lives as long as KJB. */
    suspend fun close() = scope.coroutineContext.job.cancelAndJoin()

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()

    /**
     * Android's front rule (I2c-D7): Huddle syncs while KJB is active, from now when it is; and its live link hears each
     * network the phone moves to, as Android's network callback tells it. On the main queue, where UIKit is read.
     */
    private fun watch(started: () -> Boolean) = dispatch_async(dispatch_get_main_queue()) {
        var front: Job? = null
        val center = NSNotificationCenter.defaultCenter
        center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue) { _ -> front = front ?: huddle.syncWhileInFront() }
        center.addObserverForName(UIApplicationWillResignActiveNotification, null, NSOperationQueue.mainQueue) { _ ->
            front?.cancel()
            front = null
        }
        if (started()) front = huddle.syncWhileInFront()
        networks = nw_path_monitor_create().also { monitor ->
            nw_path_monitor_set_update_handler(monitor) { _ -> socket.networkChanged() }
            nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
            nw_path_monitor_start(monitor)
        }
    }

    companion object {
        private val lock = SynchronizedObject()

        /** The process's graph, made at its first use ([graph]); a test puts its own. */
        internal var made: IosHuddleGraph? = null

        /** The process's graph over Application Support's KJB folder ([kjbFolder]) and the host in Info.plist (I2c-D4). */
        fun graph(
            folder: Path = kjbFolder(),
            plist: (String) -> String? = { NSBundle.mainBundle.objectForInfoDictionaryKey(it) as? String },
            started: () -> Boolean = { UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive },
        ): IosHuddleGraph = synchronized(lock) {
            made ?: IosHuddleGraph(folder, info(plist, "KJBHuddleHost", HUDDLE_HOST), info(plist, "KJBHuddleDomain", HUDDLE_DOMAIN), info(plist, "CFBundleShortVersionString", "")).also { graph ->
                made = graph
                graph.watch(started)
            }
        }

        /** Application Support's KJB folder, where the iPhone keeps what Android keeps in its app files (I2c-D3). */
        fun kjbFolder(): Path = checkNotNull(NSFileManager.defaultManager.URLForDirectory(NSApplicationSupportDirectory, NSUserDomainMask, null, true, null)?.path).toPath() / "KJB"

        /** Info.plist's [key]; a build without it fails in debug and goes to Android's [fallback] in release. */
        @OptIn(ExperimentalNativeApi::class)
        private fun info(read: (String) -> String?, key: String, fallback: String): String = read(key) ?: fallback.also {
            check(!kotlin.native.Platform.isDebugBinary) { "Info.plist has no $key" }
        }

        /** Android's (app/build.gradle.kts huddleHost, huddleDomain and kjbRepo in the root build). */
        private const val HUDDLE_HOST = "kjb-huddle.up.railway.app"
        private const val HUDDLE_DOMAIN = "huddle.kjb.mostafade.com"
        private const val REPOSITORY = "https://github.com/Mostafa-DE/KJB"
        private const val RETRY_MS: Long = 60_000
    }
}

/**
 * This phone's wake-up address, Firebase Messaging's registration token, as Swift hears it (KJBApp.swift), or null once it
 * is gone: kept in your profile and told to friends ([Huddle.setPush]).
 */
fun pushToken(token: String?) {
    IosHuddleGraph.graph().tokens.trySend(token)
}
