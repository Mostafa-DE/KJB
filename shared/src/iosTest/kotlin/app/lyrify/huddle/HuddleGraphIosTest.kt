package app.lyrify.huddle

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.lyrify.SecureRandom
import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import app.lyrify.books.BookChapters
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.IosBooks
import app.lyrify.dupes.ContentKeys
import app.lyrify.library.AvTagReader
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongPicture
import app.lyrify.library.SongRef
import app.lyrify.library.SongResolver
import app.lyrify.library.TagsRead
import app.lyrify.lyrics.EmbeddedLyrics
import app.lyrify.player.AvNodeGraph
import app.lyrify.player.CoverFound
import app.lyrify.player.IosPlayerGraph
import app.lyrify.player.Move
import app.lyrify.player.NodeGraph
import app.lyrify.player.OfflineOutput
import app.lyrify.player.Phone
import app.lyrify.player.PhoneStates
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Render
import app.lyrify.player.SlotEngineTest
import app.lyrify.player.SongFormat
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.fixture
import app.lyrify.player.longSong
import app.lyrify.player.mainUntil
import app.lyrify.player.wav
import app.lyrify.settings.CampSettings
import app.lyrify.settings.HuddleSettings
import app.lyrify.settings.IosSettings
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.ReceivedSongs
import app.lyrify.settings.Settings
import app.lyrify.sinceBootNanos
import app.lyrify.stats.DriverSql
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayEvents
import app.lyrify.tags.PayloadHash
import io.ktor.http.HttpHeaders
import io.ktor.server.request.uri
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFileNumber
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSRunLoop
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.create
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyDefaultPlaybackRate
import platform.Network.nw_interface_type_cellular
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create_with_type
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_t
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIColor
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIRectFill
import platform.darwin.dispatch_get_main_queue
import platform.posix.chmod
import platform.posix.usleep
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The iPhone's Huddle graph (I2c-b) over a folder of its own: KJB's launch ([IosHuddleGraph.graph] with Info.plist and
 * the app's state as seams), where its files go, the wake-up address over a stand-in for Swift's Firebase, the front rule,
 * the host it asks, an unreadable plays.db at launch (I2c-a's rule, end to end), its Camp, and friends' song
 * files (I2d) with a [SongServer]. On CI only, on the simulator.
 */
class HuddleGraphIosTest {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-graph-${Random.nextLong().toULong()}"
    private val graphs = mutableListOf<IosHuddleGraph>()
    private val asked = mutableListOf<String>()
    private val plist = mapOf("KJBHuddleHost" to "kjb-huddle.test", "KJBHuddleDomain" to "kjb.test", "CFBundleShortVersionString" to "4.6.0")
    private var startedAsked = 0
    private var favourites = emptyList<SongRef>()

    /** No network: each request is noted and goes nowhere. */
    private val offline = object : HttpPort {
        override suspend fun exchange(request: HttpRequest): HttpAnswer = HttpAnswer.Unsent.also { asked += request.url }
    }

    /** A server that takes all it is given. */
    private val online = object : HttpPort {
        override suspend fun exchange(request: HttpRequest): HttpAnswer = HttpAnswer.Answered(if (request.url.endsWith("messages/send")) 201 else 200, emptyMap(), "{}".encodeToByteArray())
    }

    /**
     * Swift's Firebase as 13.2.0 is by its source: it tells its address by itself as it starts and once one is made, makes
     * none without Apple's token, and has none to delete (6) before the first. It answers at once.
     */
    private class StandInFirebase : SwiftFirebase {
        /** Every step asked, in order; a new list each time, as Kotlin asks on threads of its own. */
        @Volatile
        var steps = emptyList<String>()
            private set
        val deletes: Int get() = steps.count { it == "delete" }
        @Volatile
        var address: String? = null
        var config = true

        /** Each delete's error; null once they succeed. */
        @Volatile
        var fails: Int? = null

        /** The next delete is answered by [answerDelete] only. */
        @Volatile
        var holdsDelete = false
        var answerDelete: () -> Unit = {}
            private set

        /** Whether Apple gives a token. */
        @Volatile
        var apple = true

        /** False: an address made is told by itself alone. */
        @Volatile
        var answers = true
        private var made = 0
        private var registered = false
        private var started = false

        override fun start(answer: (Boolean) -> Unit) {
            steps += "start"
            if (config && !started) {
                started = true
                address?.let(::pushToken)
            }
            answer(config)
        }

        override fun register(answer: (Boolean) -> Unit) {
            steps += "register"
            registered = apple
            answer(apple)
        }

        override fun token(answer: (String?) -> Unit) {
            steps += "token"
            if (address == null && registered) address = "wren-${++made}".also(::pushToken)
            if (answers) answer(address)
        }

        override fun deleteToken(answer: (Int?) -> Unit) {
            val error = fails ?: if (address == null) 6 else null
            if (fails == null) {
                address = null
                pushToken(null)
            }
            if (holdsDelete) answerDelete = { answer(error) }
            steps += "delete"
            if (!holdsDelete) answer(error)
        }
    }

    private val firebase = StandInFirebase()

    private val libraries = mutableListOf<IosLibraryGraph>()

    /** The calls [SongServer] answered, by name, and what KJB asked iOS for in the background and gave back, as they came. */
    private val calls = MutableStateFlow<List<String>>(emptyList())
    private val tasks: List<String> get() = calls.value.filter { it == "asked" || it == "given back" }

    /** The real player over the graph ([playing]), its output, and the main queue's work of a test. */
    private var player: IosPlayerGraph? = null
    private var output: OfflineOutput? = null
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    /** Dispatchers.IO is held ([holdIo]). */
    private val held = MutableStateFlow(false)

    /** The threads of Dispatchers.IO that [holdIo] has. */
    private val holding = MutableStateFlow(0)

    /** Dispatchers.IO had a thread left while [held]. */
    private val threadLeft = MutableStateFlow(false)

    /** What is left of the player's own background time. */
    private var playersMs = 30_000L

    /** The player's phone: no other sound, and its own background time given back told in [calls]. */
    private inner class PlayersPhone(private val route: () -> OutputKey) : Phone {
        override val output: OutputKey get() = route()
        override val taskLeftMs get() = playersMs
        override val othersSound = false

        override fun activate(): Boolean = true

        override fun deactivate() = Unit

        override fun beginTask() = Unit

        override fun endTask() = calls.update { it + PLAYER_DONE }
    }

    /** iOS ending the time it gave last. */
    private var expire: () -> Unit = {}

    private fun library(home: Path = folder, settings: Settings = Settings(), tags: (Song) -> Song = { it }): IosLibraryGraph {
        FileSystem.SYSTEM.createDirectories(home / "Documents")
        return IosLibraryGraph(home / "Documents", { _, song, _ -> TagsRead.Read(tags(song)) }, flowOf(settings)).also { libraries += it }
    }

    private fun graph(
        host: String = "kjb-huddle.test",
        http: HttpPort = offline,
        home: Path = folder,
        library: IosLibraryGraph = library(home),
        sockets: SocketPort? = KtorSockets(),
        unlocked: UnlockedFiles = UnlockedFiles(),
        settings: Settings = Settings(),
    ) = IosHuddleGraph(home, home / "Documents", library, flowOf(settings), flowOf(emptyList()), host, "kjb.test", "4.6.0", http, sockets, unlocked = unlocked, playing = IosHuddleGraph.sounding).also { graphs += it }

    /**
     * The process's graph as KJB's launch makes it, over [folder], with [info] as Info.plist and KJB [started] or not. A
     * friend's song is saved at once unless [received] says so; the player's [queues] and the playlists have none.
     */
    private fun launch(info: Map<String, String> = plist, started: Boolean = false, http: HttpPort = offline, library: IosLibraryGraph = library(), sockets: SocketPort = KtorSockets(), paths: (heard: (nw_path_t) -> Unit) -> () -> Unit = { {} }, picture: (SongPicture) -> CoverFound<ByteArray>? = SongPicture::read, received: ReceivedSongs = ReceivedSongs.ALWAYS_KEEP, queues: Flow<QueueBook?> = flowOf(QueueBook())) = IosHuddleGraph.graph(
        { folder }, info::get, { http }, { folder / "Documents" }, { library }, { flowOf(Settings(huddle = HuddleSettings(received = received))) }, { flowOf(favourites) },
        sockets = { sockets },
        awake = { expired ->
            calls.update { it + "asked" }
            expire = expired
            { calls.update { it + "given back" } }
        },
        paths = paths,
        picture = picture,
        queues = queues,
        playlists = flowOf(PlaylistsState()),
        updateLists = { change -> change(PlaylistsState()) == PlaylistsState() },
    ) {
        startedAsked++
        started
    }

    /** The stand-in on 127.0.0.1 [port] for the configured host, over plain HTTP; any other host's request is noted and goes nowhere. */
    private fun local(port: Int) = object : HttpPort {
        override suspend fun exchange(request: HttpRequest): HttpAnswer = if (request.url.startsWith("https://kjb-huddle.test/")) {
            KtorHttp().exchange(HttpRequest(request.method, request.url.replace("https://kjb-huddle.test/", "http://127.0.0.1:$port/"), request.headers, request.body, request.connectMs, request.readMs, request.maxBytes, request.readsBodyOf))
        } else {
            HttpAnswer.Unsent.also { asked += request.url }
        }
    }

    /**
     * [http] with a clock that goes on: in ms with a fraction, as Huddle's own, since samples in whole ms can contradict each
     * other when an answer takes far less than one, and at this phone's own pace, as a date being corrected runs off it.
     */
    private fun clocked(http: HttpPort): HttpPort {
        val serverAhead = Clock.System.now().toEpochMilliseconds() * 1_000_000 - sinceBootNanos()
        return HttpPort { request ->
            if (request.url.endsWith("/clock")) {
                val at = serverAhead + sinceBootNanos()
                HttpAnswer.Answered(200, emptyMap(), "{\"now\":${at / 1_000_000}.${(at % 1_000_000).toString().padStart(6, '0')}}".encodeToByteArray())
            } else {
                http.exchange(request)
            }
        }
    }

    private val key = ByteArray(32) { 7 }

    /** A friend on KJB 4.2: a song sent to them goes up at once. */
    private val kit = Friend("f-kit", "Kit", "out-kit", "in-kit", HuddleCrypto.encode(key), HuddleCrypto.encode(key), "join-kit", addedAt = 1, level = Messages.FILE_LEVEL)

    /** Huddle in [home] with [friends], Kit alone unless named. */
    private fun befriend(home: Path = folder, friends: List<Friend> = listOf(kit), invites: List<PendingInvite> = emptyList()) {
        FileSystem.SYSTEM.createDirectories(home / "huddle")
        FileSystem.SYSTEM.write(home / "huddle" / "huddle.json") { writeUtf8(HuddleJson.encode(HuddleState(name = "Wren", self = "s-wren", level = Messages.LEVEL, friends = friends, invites = invites))) }
    }

    /** [size] bytes, never 0xFF, so no MPEG frame: their hash is by the bytes. */
    private fun audio(size: Int) = ByteArray(size) { (it % 251).toByte() }

    /** The one song in [library], once it is read. */
    private suspend fun song(library: IosLibraryGraph): Song = withTimeout(10.seconds) { library.repository.state.first { (it as? LibraryState.Ready)?.library?.songs?.size == 1 } as LibraryState.Ready }.library.songs.single()

    /**
     * Huddle's server and its bucket for one song file of [size] bytes: each part PUT waits till [let] has let it through,
     * and [sealed] is what a download gives. Its `clock` goes on from 1,800,000,000,000, in ms with a fraction. [inbox] is
     * handed out to the first read. A new file is the next of [files], then the last again.
     */
    private inner class SongServer(private val size: Long, private val sealed: List<ByteArray> = emptyList(), private var inbox: String? = null, let: Int = Int.MAX_VALUE, files: List<String> = listOf(FILE)) : HttpPort {
        private val files = MutableStateFlow(files)
        private val ahead = 1_800_000_000_000_000_000 - sinceBootNanos()
        private val parts = (FileSeal.records(size) + FileSeal.PART_RECORDS - 1) / FileSeal.PART_RECORDS
        val let = MutableStateFlow(let)

        /** Parts whose PUT began, or GETs of the friend's; and the bodies that went up, by part. */
        val begun = MutableStateFlow(0)
        val up = MutableStateFlow<Map<Int, ByteArray>>(emptyMap())

        /** The file of each PUT, as they began. */
        val sent = MutableStateFlow<List<String>>(emptyList())

        /** How many of the PUTs let through next the bucket answers with an error. */
        val errors = MutableStateFlow(0)

        /** How many of the next cards get no answer. */
        val unanswered = MutableStateFlow(0)

        /** How many of the next cards Kit's full mailbox refuses. */
        val refused = MutableStateFlow(0)

        /** The friend's upload is up; and whether a GET of it is answered now, or waits. */
        val there = MutableStateFlow(true)
        val gives = MutableStateFlow(true)

        override suspend fun exchange(request: HttpRequest): HttpAnswer {
            val name = request.url.substringAfterLast("/api/v1/")
            val links = (0 until parts).joinToString(",") { "\"https://bucket.test/$it\"" }
            return when {
                request.method == "PUT" -> {
                    val place = begun.updateAndGet { it + 1 }
                    sent.update { it + request.url.split('/').takeLast(2).first() }
                    let.first { it >= place }
                    if (errors.getAndUpdate { maxOf(0, it - 1) } > 0) return answer(500, "")
                    up.update { it + (request.url.substringAfterLast('/').toInt() to checkNotNull(request.body)) }
                    answer(200, "")
                }
                request.method == "GET" && !there.value -> answer(404, "")
                request.method == "GET" -> {
                    begun.update { it + 1 }
                    gives.first { it }
                    val (from, to) = request.headers.getValue("Range").removePrefix("bytes=").split('-').map(String::toInt)
                    HttpAnswer.Answered(206, emptyMap(), sealed[request.url.substringAfterLast('/').toInt()].copyOfRange(from, to + 1))
                }
                name == "files/create" -> files.getAndUpdate { if (it.size > 1) it.drop(1) else it }.first().let { file ->
                    answer(201, """{"file":"$file","parts":$parts,"expiresAt":4000000000000,"urls":[${(0 until parts).joinToString(",") { "\"https://bucket.test/$file/$it\"" }}]}""")
                }
                name == "files/download" -> answer(200, """{"size":$size,"parts":$parts,"expiresAt":4000000000000,"complete":${there.value},"urls":[$links]}""")
                name == "clock" -> answer(200, """{"now":${(ahead + sinceBootNanos()) / 1e6}}""")
                name == "messages/inbox" -> inbox?.let { answer(200, it) }.also { inbox = null } ?: HttpAnswer.Unsent
                name == "messages/send" -> when {
                    unanswered.getAndUpdate { maxOf(0, it - 1) } > 0 -> HttpAnswer.Unsent
                    refused.getAndUpdate { maxOf(0, it - 1) } > 0 -> answer(409, """{"error":"mailbox_full"}""")
                    else -> answer(201, "{}")
                }
                name == "files/done" -> ((0 until parts) - up.value.keys).let { missing ->
                    if (missing.isEmpty()) answer(200, "{}") else answer(409, """{"missing":$missing,"urls":[${missing.joinToString(",") { "\"https://bucket.test/$it\"" }}]}""")
                }
                name.startsWith("files/") || name == "messages/ack" -> answer(200, "{}")
                else -> HttpAnswer.Unsent
            }.also { if (it is HttpAnswer.Answered) calls.update { all -> all + name } }
        }

        private fun answer(status: Int, body: String) = HttpAnswer.Answered(status, emptyMap(), body.encodeToByteArray())
    }

    /** The main queue, where the front rule lives, run until [done], [output] rendered meanwhile; false when [within] passed first. */
    private fun mainUntil(within: Duration = 10.seconds, done: () -> Boolean): Boolean {
        val end = TimeSource.Monotonic.markNow() + within
        while (!done()) {
            if (end.hasPassedNow()) return false
            output?.render()
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
        }
        return true
    }

    private fun post(name: String?) = NSNotificationCenter.defaultCenter.postNotificationName(checkNotNull(name), null)

    private fun link(host: String): String {
        val random = SecureRandom()
        return Invites.link(host, Invite(HuddleCrypto.keyPair(random).public, ByteArray(Invites.TOKEN_BYTES).also(random::nextBytes), "Rook", null), random)
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun excluded(path: Path): Boolean? =
        (NSURL.fileURLWithPath(path.toString()).resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)?.get(NSURLIsExcludedFromBackupKey) as? NSNumber)?.boolValue

    @AfterTest
    fun close() {
        held.value = false
        val engine = output?.engine
        output = null
        player?.close()?.let { work -> assertTrue(mainUntil { work.isCompleted }, "the player is not closed") }
        engine?.stop()
        scope.cancel()
        // The main queue runs meanwhile: a part about to begin asks there.
        val closing = CoroutineScope(Dispatchers.Default).launch {
            IosHuddleGraph.made?.close()
            graphs.forEach { it.close() }
            libraries.forEach { it.close() }
        }
        assertTrue(mainUntil(20.seconds) { closing.isCompleted })
        IosHuddleGraph.made = null
        IosHuddleGraph.sounding.value = false
        while (IosHuddleGraph.played.tryReceive().isSuccess) Unit
        FileSystem.SYSTEM.deleteRecursively(folder)
        assertFalse(threadLeft.value, "Dispatchers.IO has more than $IO_THREADS threads: KJB's work was not held, so this test showed nothing")
    }

    @Test
    fun `the graph keeps the name it was given in its folder and a new graph reads it back`() = runBlocking {
        val first = graph()
        assertTrue(first.huddle.setName("Wren"))
        first.close()

        assertEquals("Wren", graph().huddle.state.first().name)
        assertTrue(FileSystem.SYSTEM.exists(folder / "huddle" / "huddle.json"))
        assertEquals(listOf(true, false), listOf(folder / "huddle", folder).map(::excluded), "only huddle.json's folder is left out of backups")
    }

    @Test
    fun `an answer to Is this the song is kept in the graph's folder and a new graph reads it back`() = runBlocking {
        val answer = CardAnswer(CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000), "Music/Paper Lantern.mp3", yes = true)
        val first = graph()
        first.answer(answer.song, answer.path, answer.yes)
        assertEquals(listOf(answer), withTimeoutOrNull(5.seconds) { first.answers.kept.first { it.isNotEmpty() } })
        // It shows before it is written, and close() drops a write not done.
        assertTrue(mainUntil { FileSystem.SYSTEM.exists(folder / "datastore" / "card-answers.json") }, "written")
        first.close()

        assertEquals(listOf(answer), graph().answers.kept.first())
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `a huddle_json not to be read yet is asked nothing for and nothing is lost and its friends show once it can be read`() = runBlocking {
        val kit = Friend("f-kit", "Kit", "out-kit", "in-kit", "ok", "ik", "join-kit", addedAt = 1)
        val text = HuddleJson.encode(HuddleState(name = "Wren", self = "s-wren", level = Messages.LEVEL, friends = listOf(kit)))
        val file = folder / "huddle" / "huddle.json"
        FileSystem.SYSTEM.createDirectories(checkNotNull(file.parent))
        FileSystem.SYSTEM.write(file) { writeUtf8(text) }
        FileSystem.SYSTEM.createDirectories(folder / "huddle-photos")
        FileSystem.SYSTEM.write(folder / "huddle-photos" / "f-kit.jpg") { write(ByteArray(64)) }
        // As the phone has it before its first unlock after a restart: there, but not to be read. The graph's own store reads
        // it again in real time, so the waits here are real too.
        chmod(file.toString(), 0u)
        val huddle = graph().huddle
        val shown = MutableStateFlow<HuddleState?>(null)
        val screen = launch(Dispatchers.Default) { huddle.state.collect { shown.value = it } }
        assertEquals(emptyList(), withTimeoutOrNull(10_000) { shown.first { it != null } }?.friends)
        assertTrue(huddle.sync())
        assertFalse(huddle.setPush("token-wren"))
        assertEquals(emptyList(), asked)
        assertTrue(FileSystem.SYSTEM.exists(folder / "huddle-photos" / "f-kit.jpg"))

        chmod(file.toString(), 0x180u) // 0600
        assertEquals(text, FileSystem.SYSTEM.read(file) { readUtf8() })
        assertFalse(huddle.sync(), "Kit's mailbox is asked, offline")
        assertTrue(asked.isNotEmpty())
        assertEquals(listOf(kit), withTimeoutOrNull(10_000) { shown.first { it?.friends?.isNotEmpty() == true } }?.friends)
        assertTrue(huddle.setPush("token-wren"))
        assertEquals(listOf(kit), HuddleJson.decode(FileSystem.SYSTEM.read(file) { readUtf8() }).friends)
        screen.cancel()
    }

    @Test
    fun `KJB's launch builds the graph from Info plist over its folder and installs the front rule once`() = runBlocking {
        val made = launch(started = true)

        assertTrue(FileSystem.SYSTEM.exists(folder / "huddle"), "the folder is made")
        assertNotNull(made.huddle.parse(link("kjb-huddle.test")), "the host")
        assertNotNull(made.huddle.parse(link("kjb.test")), "the domain")
        assertNull(made.huddle.parse(link("huddle.kjb.mostafade.com")), "Info.plist's, not Android's default")
        assertTrue(mainUntil { checkNotNull(made.socket).wanted }, "KJB started: Huddle syncs")
        assertSame(made, IosHuddleGraph.graph({ folder }, plist::get, { offline }) {
            startedAsked++
            true
        }, "the push entry's graph")
        post(UIApplicationWillEnterForegroundNotification)
        assertFalse(mainUntil(500.milliseconds) { startedAsked > 1 }, "the front rule is installed once")
    }

    @Test
    fun `whether the player sounds is told with no graph made and while one is being made`() {
        IosHuddleGraph.sounding.value = true
        assertNull(IosHuddleGraph.made)

        val library = library()
        val underWay = MutableStateFlow(false)
        val made = MutableStateFlow(false)
        val work = CoroutineScope(Dispatchers.Default)
        val making = work.launch {
            IosHuddleGraph.graph({ folder.also { underWay.value = true; runBlocking { made.first { it } } } }, plist::get, { offline }, { folder / "Documents" }, { library }, { flowOf(Settings()) }, { flowOf(emptyList()) }, paths = { {} }) { false }
        }
        val told = runCatching {
            assertTrue(mainUntil { underWay.value }, "not being made")
            val telling = work.launch { IosHuddleGraph.sounding.value = false }
            assertTrue(mainUntil { telling.isCompleted }, "it waits for the graph")
            made.value = true
            assertTrue(mainUntil(20.seconds) { making.isCompleted }, "not made")
            IosHuddleGraph.sounding.value = true
            assertTrue(checkNotNull(IosHuddleGraph.made).playing.value, "the graph made hears it")
        }
        made.value = true
        work.cancel()
        // The main queue goes on meanwhile: a graph half made may still need it.
        val ended = mainUntil(20.seconds) { work.coroutineContext.job.isCompleted }
        told.getOrThrow()
        assertTrue(ended, "the graph's making goes on after its cancel")
    }

    @Test
    fun `the graph hears from the phone that its network is unmetered as Android's network callback does`() = runBlocking {
        val made = launch(paths = ::pathMonitor)
        assertFalse(made.unmetered.value, "nothing until the phone tells")
        // CI's Mac is on a cable: the simulator's network is neither cellular nor a hotspot, nor in Low Data Mode.
        assertTrue(mainUntil { made.unmetered.value })
    }

    @Test
    fun `a blank version in Info plist fails a debug build as a missing one does`() {
        val thrown = assertFailsWith<IllegalStateException> { launch(plist + ("CFBundleShortVersionString" to " ")) }
        assertEquals("Info.plist has no CFBundleShortVersionString", thrown.message)
    }

    @Test
    fun `Huddle syncs from the foreground to the background as Android's start and stop`() = runBlocking {
        val made = launch(started = false)
        assertTrue(mainUntil { startedAsked == 1 }, "the front rule is installed")
        assertFalse(checkNotNull(made.socket).wanted)

        post(UIApplicationWillEnterForegroundNotification)
        assertTrue(mainUntil { checkNotNull(made.socket).wanted }, "in the foreground")
        post(UIApplicationWillResignActiveNotification)
        assertFalse(mainUntil(500.milliseconds) { !checkNotNull(made.socket).wanted }, "Control Center or a call banner keeps the sync")
        post(UIApplicationDidEnterBackgroundNotification)
        assertTrue(mainUntil { !checkNotNull(made.socket).wanted }, "in the background")
    }

    /** The state huddle.json holds from a run before. */
    private fun stored(push: String?, vararg friends: String) {
        FileSystem.SYSTEM.createDirectories(folder / "huddle")
        val key = HuddleCrypto.encode(ByteArray(32))
        FileSystem.SYSTEM.write(folder / "huddle" / "huddle.json") {
            writeUtf8(HuddleJson.encode(HuddleState(name = "Wren", self = "s-wren", level = Messages.LEVEL, friends = friends.map { Friend("f-$it", it, "out-$it", "in-$it", key, key, "join-$it", addedAt = 1) }, push = push)))
        }
    }

    /** The items the notification extension was given, null for none left. */
    private val items = MutableStateFlow<List<String?>>(emptyList())
    private val keys = NotifyKeys { item -> items.update { it + item }.let { true } }

    @Test
    fun `KJB's launch gives the notification extension its friends' keys and the last goodbye takes them away`() = runBlocking {
        befriend()
        val made = launch(http = online)
        startHuddle(firebase, keys)
        assertTrue(mainUntil { items.value.isNotEmpty() }, "nothing given")
        assertEquals(listOf<String?>("""{"asks":true,"friends":[{"box":"in-kit","key":"${HuddleCrypto.encode(key)}","name":"Kit","level":2}]}"""), items.value)
        assertTrue(made.huddle.remove(kit.id))
        assertTrue(mainUntil { items.value.size == 2 }, "not taken away")
        assertNull(items.value.last())
    }

    /** huddle.json's address once it is [push]; huddle.json not to be read at first may be read again up to 16 s later. */
    private suspend fun IosHuddleGraph.addressed(push: String) {
        assertNotNull(withTimeoutOrNull(20_000) { huddle.state.first { it.push == push } }, "not $push: ${huddle.state.first().push}, asked ${firebase.steps}")
    }

    @Test
    fun `KJB with no friend asks Firebase and Apple for nothing at its start nor back in front`() = runBlocking {
        val made = launch(started = true, http = online)
        startHuddle(firebase, keys)
        assertTrue(mainUntil { checkNotNull(made.socket).wanted && made.address != null }, "KJB started")
        assertTrue(mainUntil { items.value.isNotEmpty() }, "the keychain left as it was")
        assertEquals(listOf<String?>(null), items.value, "what a KJB deleted before left there goes")
        post(UIApplicationDidEnterBackgroundNotification)
        post(UIApplicationWillEnterForegroundNotification)
        assertFalse(mainUntil(1.seconds) { firebase.steps.isNotEmpty() }, "asked ${firebase.steps}")
        // On a slow machine that second may end before the address is looked at: the first friend's steps are then not the first.
        assertTrue(made.huddle.setName("Wren"))
        assertTrue(made.huddle.accept(checkNotNull(made.huddle.parse(link("kjb-huddle.test")))) is Accepted.Joined)
        made.addressed("wren-1")
        assertEquals(listOf("start", "delete", "start", "register", "token"), firebase.steps.take(5))
    }

    @Test
    fun `the first friend starts Firebase and the last one gone has the address deleted and none made till the next`() = runBlocking {
        val made = launch(http = online)
        startHuddle(firebase, keys)
        assertTrue(made.huddle.setName("Wren"))
        val rook = (made.huddle.accept(checkNotNull(made.huddle.parse(link("kjb-huddle.test")))) as Accepted.Joined).friend
        made.addressed("wren-1")
        assertEquals(listOf("start", "delete", "start", "register", "token"), firebase.steps.take(5))
        assertNotNull(withTimeoutOrNull(10_000) { made.huddle.state.first { it.outbox.isEmpty() } }, "not told")

        assertTrue(made.huddle.remove(rook.id))
        // Once more, with nothing left to delete, when they went just as KJB looked at its friends again.
        assertTrue(mainUntil { firebase.deletes >= 2 && firebase.address == null }, "not deleted: ${firebase.steps}")
        val asked = firebase.steps.count { it == "token" }
        assertFalse(mainUntil(1.seconds) { firebase.steps.count { it == "token" } > asked }, "asked for one with no friend")
        assertTrue(firebase.deletes <= 3, "deleted on and on: ${firebase.steps}")
        assertNull(made.huddle.state.first().push)

        assertTrue(made.huddle.accept(checkNotNull(made.huddle.parse(link("kjb-huddle.test")))) is Accepted.Joined)
        made.addressed("wren-2")
    }

    @Test
    fun `a new phone whose delete fails at first tells its first friend an address once KJB is opened again`() = runBlocking {
        val made = launch(http = online)
        firebase.fails = 4
        startHuddle(firebase, keys)
        assertTrue(made.huddle.setName("Wren"))
        assertTrue(made.huddle.accept(checkNotNull(made.huddle.parse(link("kjb-huddle.test")))) is Accepted.Joined)
        assertTrue(mainUntil { firebase.deletes >= 1 }, "not asked ${firebase.steps}")
        assertFalse(mainUntil(500.milliseconds) { "token" in firebase.steps }, "asked before the delete was done")
        val failed = firebase.deletes
        firebase.fails = null
        // The answer to the asking gets lost: Firebase's own telling of the address made brings it.
        firebase.answers = false
        post(UIApplicationWillEnterForegroundNotification)
        made.addressed("wren-1")
        assertEquals(failed + 1, firebase.deletes)
    }

    @Test
    fun `KJB with friends starts Firebase as it is launched and tells them an address Firebase changed meanwhile`() = runBlocking {
        stored("wren-old", "Kit")
        firebase.address = "wren-new"
        launch(http = online).also { startHuddle(firebase, keys) }.addressed("wren-new")
        assertEquals(0, firebase.deletes)
        assertTrue("register" in firebase.steps)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `KJB launched before the first unlock after a restart starts Firebase only once huddle_json can be read`() = runBlocking {
        // Firebase's check-in in the keychain opens with the first unlock too: started before, it would say there is no address to delete.
        stored("wren-old", "Kit")
        firebase.address = "wren-new"
        val file = (folder / "huddle" / "huddle.json").toString()
        chmod(file, 0u)
        val made = launch(http = online)
        startHuddle(firebase, keys)
        assertTrue(mainUntil { startedAsked == 1 && made.address != null }, "the front rule is installed")
        post(UIApplicationWillEnterForegroundNotification)
        assertFalse(mainUntil(2.seconds) { firebase.steps.isNotEmpty() }, "asked ${firebase.steps}")

        chmod(file, 0x180u) // 0600
        made.addressed("wren-new")
        assertEquals("start", firebase.steps.first())
        assertEquals(0, firebase.deletes)
    }

    @Test
    fun `the old address Firebase tells as it starts is not told to friends again while its delete is owed`() = runBlocking {
        // A friend went, the delete failed and KJB ended.
        stored(null, "Kit")
        firebase.address = "wren-old"
        firebase.fails = 4
        val made = launch(http = online)
        startHuddle(firebase, keys)
        assertTrue(mainUntil { firebase.deletes == 1 })
        assertFalse(mainUntil(1.seconds) { runBlocking { made.huddle.state.first().push != null } }, "the old address is kept again")
        firebase.fails = null
        post(UIApplicationWillEnterForegroundNotification)
        made.addressed("wren-1")
        assertEquals(2, firebase.deletes)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `an address Firebase tells just before its delete is done is not kept after it`() = runBlocking {
        stored(null, "Kit")
        // No new address is made meanwhile, which would take the old one's place.
        firebase.apple = false
        val made = launch(http = online)
        startHuddle(firebase, keys)
        assertTrue(mainUntil { "register" in firebase.steps }, "not deleted: ${firebase.steps}")
        firebase.holdsDelete = true
        // On this thread: its delete is done while the graph's threads are all taken, so what was told before it is looked at after.
        val trying = async { checkNotNull(made.address).check() }
        withTimeout(10.seconds) { while (firebase.deletes < 2) delay(10) }
        val taken = MutableStateFlow(0)
        val free = MutableStateFlow(false)
        val told = try {
            repeat(IO_THREADS) {
                launch(Dispatchers.IO) {
                    taken.update { it + 1 }
                    while (!free.value) usleep(1_000u)
                }
            }
            withTimeout(10.seconds) { taken.first { it == IO_THREADS } }
            val before = made.scope.coroutineContext.job.children.toSet()
            pushToken("wren-old")
            firebase.answerDelete()
            // Each turn the answer takes to the count of deletes.
            repeat(10) { yield() }
            (made.scope.coroutineContext.job.children.toSet() - before).single()
        } finally {
            free.value = true
        }
        withTimeout(10.seconds) { told.join() }
        assertFalse(trying.await())
        assertNull(made.huddle.state.first().push, "the deleted address is kept")
        firebase.holdsDelete = false
        firebase.apple = true
        post(UIApplicationWillEnterForegroundNotification)
        made.addressed("wren-1")
    }

    @Test
    fun `an address Firebase changes by itself is told and none told changes nothing`() = runBlocking {
        stored("wren-old", "Kit")
        firebase.address = "wren-old"
        val made = launch(http = online)
        startHuddle(firebase, keys)
        assertTrue(mainUntil { "token" in firebase.steps }, "not started: ${firebase.steps}")
        firebase.address = "wren-new"
        pushToken("wren-new")
        made.addressed("wren-new")
        pushToken(null)
        assertFalse(mainUntil(1.seconds) { runBlocking { made.huddle.state.first().push == null } }, "cleared")
        assertEquals(0, firebase.deletes)
    }

    @Test
    fun `a build without Firebase's config keeps what it has and asks for nothing else`() = runBlocking {
        stored("wren-old", "Kit")
        firebase.config = false
        val made = launch(http = online)
        startHuddle(firebase, keys)
        assertTrue(mainUntil { firebase.steps.isNotEmpty() }, "not asked to start")
        assertFalse(mainUntil(500.milliseconds) { firebase.steps.any { it != "start" } }, "asked ${firebase.steps}")
        assertEquals("wren-old", made.huddle.state.first().push)
    }

    @Test
    fun `a song sent before an app update goes up whole from the container KJB has after it`() = runBlocking {
        val bytes = audio(300_000)
        val (before, after) = folder / "before" to folder / "after"
        befriend(before)
        FileSystem.SYSTEM.createDirectories(before / "Documents")
        FileSystem.SYSTEM.write(before / "Documents" / "Paper Lantern.mp3") { write(bytes) }
        val server = SongServer(bytes.size.toLong())
        val old = library(before)
        // No network: the song waits in the book.
        val first = graph(http = server, home = before, library = old)
        assertEquals(SendAnswer.SENT, first.files.send(song(old), listOf("f-kit"), note = null))
        first.close()
        old.close()
        assertEquals(0, server.begun.value)
        FileSystem.SYSTEM.atomicMove(before, after)

        val book = FileSystem.SYSTEM.read(after / "huddle" / "huddle-files.json") { readUtf8() }
        assertTrue("kjb-docs:/Paper Lantern.mp3" in book, book)
        assertFalse("before" in book, "no container's path is kept")
        val second = graph(http = server, home = after)
        second.network.value = FileNetwork.WIFI
        second.front.value = true
        assertTrue(mainUntil(20.seconds) { "messages/send" in calls.value }, "Kit's card goes once the song is up")
        val fileKey = checkNotNull(HuddleCrypto.decode(checkNotNull(Regex(""""key":"([^"]+)"""").find(book)).groupValues[1]))
        val sealed = server.up.value.getValue(0)
        val records = FileSeal.records(bytes.size.toLong())
        val opened = (0 until records).map { record ->
            val from = FileSeal.offset(record).toInt()
            checkNotNull(FileSeal.open(fileKey, record, record == records - 1, sealed.copyOfRange(from, minOf(sealed.size, from + FileSeal.SEALED_RECORD_BYTES))))
        }
        assertContentEquals(bytes, opened.reduce(ByteArray::plus))
    }

    /** [bytes], their audio [hash], as a friend's song file, and as the server has it. */
    private fun friendsFile(bytes: ByteArray, ending: String = "mp3", hash: String = "bytes:${bytes.size}:${bytes.toByteString().sha256().hex()}"): Pair<SongFile, ByteArray> {
        val size = bytes.size.toLong()
        val fileKey = ByteArray(32) { 9 }
        val sealed = sealPart({ offset, into -> bytes.copyInto(into, 0, offset.toInt(), offset.toInt() + into.size) }, fileKey, size, 0).second
        return SongFile(hash, ending, FILE, "kjb-huddle.test", size, 1, 4_000_000_000_000, HuddleCrypto.encode(fileKey), HuddleCrypto.encode(ByteArray(32) { 5 })) to sealed
    }

    /** A server with [bytes], their audio [hash], as Rook's song [title], its card in the first read's inbox. */
    private fun friendsSong(bytes: ByteArray, title: String = "Paper Lantern", ending: String = "mp3", hash: String = "bytes:${bytes.size}:${bytes.toByteString().sha256().hex()}"): SongServer {
        val (file, sealed) = friendsFile(bytes, ending, hash)
        val card = Message.Share("m1", 1_800_000_000_000, Card(CardKind.SONG, listOf(CardSong(title, "Rook", null, 200_000)), file = file))
        return SongServer(file.size, listOf(sealed), inbox(card))
    }

    /** What the server answers a read with while Kit's [message] waits, its [place]th. */
    private fun inbox(message: Message, place: Int = 1): String = inbox(Triple("in-kit", message, place))

    /** Each in the mailbox it names, at its place. */
    private fun inbox(vararg messages: Triple<String, Message, Int>): String = messages.joinToString(",", """{"now":1800000000000,"mailboxes":[""", "]}") { (box, message, place) ->
        val data = HuddleCrypto.encode(HuddleCrypto.seal(key, Messages.encode(message), box.encodeToByteArray(), SecureRandom()))
        """{"mailbox":"$box","messages":[{"id":"$place","sentAt":1800000000000,"data":"$data"}]}"""
    }

    @Test
    fun `each file of song files is made to be read while the phone is locked`() = runBlocking {
        befriend()
        val marked = MutableStateFlow<Set<String>>(emptySet())
        val library = library()
        val made = graph(http = friendsSong(audio(300_000)), library = library, unlocked = UnlockedFiles { file -> marked.update { it + file.name } }, settings = Settings(huddle = HuddleSettings(received = ReceivedSongs.ALWAYS_KEEP)))
        made.network.value = FileNetwork.WIFI
        made.front.value = true
        made.huddle.sync()

        assertTrue(mainUntil(20.seconds) { made.files.incoming.value[FILE]?.stage == FileStage.SAVED }, "${made.files.incoming.value}")
        assertEquals(setOf("huddle-files.json.new", "$FILE.mp3", "$FILE.mp3.got", ".Rook - Paper Lantern.mp3.part"), marked.value)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `a Listen first copy is read while the phone is locked and so is the song in Documents once kept`() = runBlocking {
        befriend()
        // By iOS's own number of each file, which it keeps where it is moved: its mark goes with it.
        fun number(file: Path) = (NSFileManager.defaultManager.attributesOfItemAtPath(file.toString(), null)?.get(NSFileSystemFileNumber) as? NSNumber)?.unsignedLongLongValue
        val marked = MutableStateFlow<Map<String, ULong?>>(emptyMap())
        val made = graph(http = friendsSong(audio(300_000)), unlocked = UnlockedFiles { file -> marked.update { it + (file.name to number(file)) } }, settings = Settings(huddle = HuddleSettings(received = ReceivedSongs.LISTEN_FIRST)))
        made.network.value = FileNetwork.WIFI
        made.front.value = true
        made.huddle.sync()

        assertTrue(mainUntil(20.seconds) { made.files.incoming.value[FILE]?.stage == FileStage.SAVED }, "${made.files.incoming.value}")
        assertEquals(setOf("huddle-files.json.new", "$FILE.mp3", "$FILE.mp3.got"), marked.value.keys)
        assertEquals(assertNotNull(number(folder / "huddle" / "listen" / "$FILE.mp3")), marked.value["$FILE.mp3"], "the copy that landed")

        assertEquals(KeepAnswer.SAVED, made.files.keep(FILE, other = false))
        assertEquals(assertNotNull(number(folder / "Documents" / "Rook - Paper Lantern.mp3")), marked.value[".Rook - Paper Lantern.mp3.part"], "the song kept")
    }

    @Test
    fun `a friend's song comes into Documents under its name and is listed`() = runBlocking {
        befriend()
        val bytes = audio(300_000)
        val library = library()
        val made = launch(started = true, http = friendsSong(bytes), library = library)
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI

        assertTrue(mainUntil(20.seconds) { (library.repository.state.value as? LibraryState.Ready)?.library?.songs?.isNotEmpty() == true }, "${made.files.incoming.value}")
        assertEquals("kjb-docs:/Rook - Paper Lantern.mp3", song(library).path)
        assertContentEquals(bytes, FileSystem.SYSTEM.read(folder / "Documents" / "Rook - Paper Lantern.mp3") { readByteArray() })
        assertTrue(mainUntil { FileSystem.SYSTEM.list(folder / "huddle" / "received").isEmpty() }, "its part goes")
        assertEquals(listOf("Rook - Paper Lantern.mp3"), FileSystem.SYSTEM.list(folder / "Documents").map { it.name })
    }

    @Test
    fun `on Listen first a friend's song plays from its card and is in Documents and the library only once kept`() = runBlocking {
        befriend()
        val bytes = audio(300_000)
        val library = library()
        val made = launch(started = true, http = friendsSong(bytes), library = library, received = ReceivedSongs.LISTEN_FIRST)
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI

        assertTrue(mainUntil(20.seconds) { made.files.incoming.value[FILE]?.stage == FileStage.SAVED }, "${made.files.incoming.value}")
        val copy = folder / "huddle" / "listen" / "$FILE.mp3"
        assertContentEquals(bytes, FileSystem.SYSTEM.read(copy) { readByteArray() })
        assertEquals(emptyList(), FileSystem.SYSTEM.list(folder / "Documents"))
        assertEquals("kjbfile://$FILE", assertNotNull(made.files.listen(made.files.incoming.value.getValue(FILE))).path)
        assertEquals(copy, made.fileOf("kjbfile://$FILE"), "the player reads it")

        assertEquals(KeepAnswer.SAVED, made.files.keep(FILE, other = false))
        assertTrue(mainUntil(20.seconds) { (library.repository.state.value as? LibraryState.Ready)?.library?.songs?.isNotEmpty() == true }, "${made.files.incoming.value}")
        assertEquals("kjb-docs:/Rook - Paper Lantern.mp3", song(library).path)
        assertContentEquals(bytes, FileSystem.SYSTEM.read(folder / "Documents" / "Rook - Paper Lantern.mp3") { readByteArray() })
        assertFalse(FileSystem.SYSTEM.exists(copy))
    }

    @Test
    fun `a Listen first copy past its 7 days stays while the player's queues can't be read and goes once they can`() = runBlocking {
        befriend()
        val book = MutableStateFlow<QueueBook?>(null)
        val made = launch(started = true, http = friendsSong(audio(300_000)), received = ReceivedSongs.LISTEN_FIRST, queues = book)
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI
        assertTrue(mainUntil(20.seconds) { made.files.incoming.value[FILE]?.stage == FileStage.SAVED }, "${made.files.incoming.value}")
        val row = made.files.incoming.value.getValue(FILE)
        assertTrue(row.landed > 0, "counted by the server's clock")
        val copy = folder / "huddle" / "listen" / "$FILE.mp3"
        made.files.putIncoming(listOf(row.copy(landed = row.landed - 8 * 24 * 60 * 60_000L)))

        made.files.resume()
        assertTrue(FileSystem.SYSTEM.exists(copy))
        book.value = QueueBook()
        made.files.resume()
        assertFalse(FileSystem.SYSTEM.exists(copy))
        assertEquals(FileStage.EXPIRED, made.files.incoming.value.getValue(FILE).stage)
    }

    @Test
    fun `no friend's card says it was not played yet as the iPhone counts no plays`() = runBlocking {
        befriend()
        val made = launch(started = true, http = friendsSong(audio(300_000)), received = ReceivedSongs.LISTEN_FIRST)
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI
        assertTrue(mainUntil(20.seconds) { made.files.incoming.value[FILE]?.stage == FileStage.SAVED }, "${made.files.incoming.value}")
        assertEquals(listOf(true), made.huddle.received(0, 100)?.map { it.played })
    }

    @Test
    fun `a friend's song the iPhone can't play stays on the server with Download songs on`() = runBlocking {
        befriend()
        val made = launch(started = true, http = friendsSong(audio(300_000), ending = "opus"))
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI

        assertTrue(mainUntil(20.seconds) { FILE in made.files.incoming.value })
        assertEquals(FileStage.HELD, made.files.incoming.value.getValue(FILE).stage)
        assertFalse(mainUntil(2.seconds) { "files/download" in calls.value }, "no byte asked for")
    }

    @Test
    fun `a song Kit adds to the iPhone's Camp goes in when the iPhone plays it and one it can't is never fetched`() = runBlocking {
        val (file, sealed) = friendsFile(audio(300_000))
        val made = camped(settings = CampSettings(membersAdd = true)) { graph(http = SongServer(file.size, listOf(sealed)), sockets = null) }
        val campId = checkNotNull(made.camp.view.value.campId)
        val member = made.huddle.state.first().friends.first { it.id == "f-kit" }
        for (added in listOf(file.copy(hash = "h-opus", ext = "opus", fileId = "song-file-copper-moon"), file)) {
            val song = CardSong("Copper Moon ${added.ext}", "Rook", null, 200_000)
            made.camp.received(member, Message.CampSignal("add-${added.ext}", 0, campId, CampSignalType.ADD, song = song, hash = added.hash))
            val card = Message.Share("share-${added.ext}", 0, Card(CardKind.SONG, listOf(song), file = added.copy(campId = campId)))
            made.files.received(member, card)
            made.camp.received(member, card)
        }
        // Changed on purpose: a host's Camp has its songs on its own timeline from its start, its player's queue is not asked.
        val next = { made.camp.view.value.state?.next.orEmpty().map { it.hash } }
        assertTrue(mainUntil(20.seconds) { next().isNotEmpty() }, "${made.files.incoming.value}")
        assertEquals(listOf(file.hash), next())
        assertEquals("kjb-docs:/Rook - Copper Moon mp3.mp3", made.files.incoming.value.getValue(file.fileId).saved)
        assertEquals(FileStage.FAILED, made.files.incoming.value.getValue("song-file-copper-moon").stage)
        assertEquals(1, calls.value.count { it == "files/download" }, "asked for once, for the one it plays")
    }

    @Test
    fun `a friend's song with its accents apart is saved and listed and found by the path it was saved under`() = runBlocking {
        befriend()
        val library = library()
        val made = launch(started = true, http = friendsSong(audio(300_000), "Cafe\u0301 Lantern"), library = library)
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI

        assertTrue(mainUntil(20.seconds) { made.files.incoming.value[FILE]?.stage == FileStage.SAVED }, "${made.files.incoming.value}")
        val listed = song(library)
        assertEquals("kjb-docs:/Rook - Caf\u00E9 Lantern.mp3", listed.path)
        // As a Camp's Save hands it on (CampSheets).
        assertEquals(listed, SongResolver(listOf(listed)).find(SongRef(checkNotNull(made.files.incoming.value.getValue(FILE).saved))))
    }

    @Test
    fun `a Camp's song comes whole to this phone also when the Camp asks for it to stream and the player gets its file and its tags`() = runBlocking {
        befriend()
        val bytes = audio(300_000)
        val made = launch(started = true, http = friendsSong(bytes))
        assertTrue(mainUntil(20.seconds) { FILE in made.files.incoming.value })
        val card = made.files.incoming.value.getValue(FILE)
        made.files.putIncoming(emptyList())

        made.files.fetch(card.file, CampFetch.STREAM)
        assertEquals(emptyMap(), made.files.streaming.value, "nothing streams")
        assertTrue(mainUntil(20.seconds) { made.files.playable(card.file.hash) != null }, "${made.files.incoming.value}")
        assertEquals(SongRef("kjbfile://$FILE"), made.files.playable(card.file.hash))
        assertContentEquals(bytes, FileSystem.SYSTEM.read(checkNotNull(made.files.file("kjbfile://$FILE")).toPath()) { readByteArray() })
        assertTrue("kjbfile://$FILE" in made.files.arriving.value)
        val cover = assertNotNull(SongPicture.of("kjbfile://$FILE"), "its cover is read from that file")
        assertContentEquals(bytes, FileSystem.SYSTEM.read(cover.file) { readByteArray() })
        assertNull(cover.folder, "and from none beside it")
    }

    @Test
    fun `a friend's song deleted in Files since is on no card once the library is read again`() = runBlocking {
        befriend()
        val library = library()
        val made = launch(started = true, http = friendsSong(audio(300_000)), library = library)
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI
        val lantern = CardSong("Paper Lantern", "Rook", null, 200_000)
        assertTrue(mainUntil(20.seconds) { made.matcher.value?.match(lantern) is Match.Found }, "${made.files.incoming.value}, ${made.matcher.value?.match(lantern)}")
        assertTrue(mainUntil { made.files.cards.value[FILE]?.stage == FileStage.SAVED }, "${made.files.cards.value}")

        FileSystem.SYSTEM.delete(folder / "Documents" / "Rook - Paper Lantern.mp3")
        library.repository.refresh()
        assertTrue(mainUntil(20.seconds) { made.matcher.value?.match(lantern) == Match.Missing }, "${made.matcher.value?.match(lantern)}")
        assertTrue(mainUntil { made.files.cards.value.isEmpty() }, "${made.files.cards.value}")
    }

    @Test
    fun `a friend's song is found by the file saved for it and another by a Yes`() = runBlocking {
        befriend()
        val library = library()
        val made = launch(started = true, http = friendsSong(audio(300_000)), library = library)
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI
        val lantern = CardSong("Paper Lantern", "Rook", null, 200_000)
        val tide = CardSong("Tide Bell", "Kit Calloway", null, 180_000)

        assertTrue(mainUntil(20.seconds) { made.matcher.value?.match(lantern) is Match.Found }, "${made.files.incoming.value}, ${made.matcher.value?.match(lantern)}")
        val here = song(library)
        assertEquals(listOf(Match.Found(here), Match.Missing), listOf(lantern, tide).map { made.matcher.value?.match(it) })
        made.answer(tide, here.path, yes = true)
        assertTrue(mainUntil { made.matcher.value?.match(tide) == Match.Found(here) }, "${made.matcher.value?.match(tide)}")
    }

    @Test
    fun `a song a Camp needs while its job waits in the background comes in time asked of iOS`() = runBlocking {
        befriend()
        val server = friendsSong(audio(300_000)).apply {
            there.value = false
            gives.value = false
        }
        val made = launch(started = true, http = server)
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI
        assertTrue(mainUntil(20.seconds) { "https://bucket.test/0" in calls.value }, "asked for before it is up: ${calls.value}")

        post(UIApplicationDidEnterBackgroundNotification)
        server.there.value = true
        // Past its 2 s wait: it gets no place while KJB is in the background.
        assertFalse(mainUntil(3.seconds) { server.begun.value > 0 }, "$tasks")
        assertEquals(tasks.count { it == "asked" }, tasks.count { it == "given back" }, "$tasks")
        made.files.fetch(made.files.incoming.value.getValue(FILE).file, CampFetch.KEEP)
        assertTrue(mainUntil(20.seconds) { tasks.lastOrNull() == "asked" }, "$tasks")
        server.gives.value = true
        assertTrue(mainUntil(20.seconds) { made.files.incoming.value[FILE]?.stage == FileStage.SAVED }, "${made.files.incoming.value}")
        assertTrue(mainUntil(20.seconds) { tasks.lastOrNull() == "given back" }, "$tasks")
    }

    /** KJB in front, sending Kit a song of five parts to [server], three of them under way. */
    private suspend fun sending(server: SongServer, http: HttpPort = server): IosHuddleGraph {
        befriend()
        val library = library()
        FileSystem.SYSTEM.write(folder / "Documents" / "Paper Lantern.mp3") { write(audio(FIVE_PARTS)) }
        library.repository.refresh()
        return launch(started = true, http = http, library = library).also { threeParts(it, library, server) }
    }

    /** [made], KJB in front, sending Kit the one song of [library], three parts of it under way at [server]. */
    private suspend fun threeParts(made: IosHuddleGraph, library: IosLibraryGraph, server: SongServer) {
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI
        assertEquals(SendAnswer.SENT, made.files.send(song(library), listOf("f-kit"), note = null))
        assertTrue(mainUntil(20.seconds) { server.begun.value == 3 }, "three at a time")
    }

    /** The main queue run till [parts] more of an upload's parts wait for KJB's front than [before] did. */
    private fun waiting(made: IosHuddleGraph, before: Int, parts: Int) = assertTrue(mainUntil(10.seconds) { made.front.subscriptionCount.value == before + parts }, "$parts wait for the front: ${made.front.subscriptionCount.value - before}")

    /** What came from the first "asked" on, by name. */
    private fun sinceAsked() = calls.value.dropWhile { it != "asked" }

    @Test
    fun `parts under way as KJB leaves the front are finished in the background and the rest go up once it is back`() = runBlocking {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        val made = sending(server)
        assertEquals(emptyList(), tasks, "nothing is asked for while KJB is in front")
        val before = made.front.subscriptionCount.value

        post(UIApplicationDidEnterBackgroundNotification)
        assertEquals(listOf("asked"), tasks, "before iOS can stop KJB")
        server.let.value = 5
        assertTrue(mainUntil { tasks.size == 2 }, "$tasks")
        assertEquals(listOf("given back"), sinceAsked().drop(4), "kept while they are under way: ${sinceAsked()}")
        waiting(made, before, 2)
        assertEquals(3, server.begun.value, "no new part in the background")
        assertEquals(listOf("asked", "given back"), tasks)

        post(UIApplicationWillEnterForegroundNotification)
        assertTrue(mainUntil(20.seconds) { "messages/send" in calls.value }, "${calls.value}")
        assertEquals((0 until 5).toSet(), server.up.value.keys)
        assertEquals(listOf("asked", "given back"), tasks)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `a last part that ends just as KJB leaves the front gives iOS's time back`() = runBlocking {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        val answered = MutableStateFlow(false)
        val ends = MutableStateFlow(false)
        val taken = MutableStateFlow(0)
        val free = MutableStateFlow(false)
        val made = sending(server) { request ->
            server.exchange(request).also {
                // The third part keeps its thread, so it is over the moment it goes on.
                if (request.method == "PUT" && server.up.value.size == 3) {
                    answered.value = true
                    while (!ends.value) usleep(1_000u)
                }
            }
        }
        try {
            server.let.value = 2
            // The main queue does not run here: the last two parts wait for it to begin, and the third alone is under way.
            withTimeout(10.seconds) { made.underWay.first { it == 1 } }
            server.let.value = 3
            withTimeout(10.seconds) { answered.first { it } }
            // More in line than Dispatchers.IO has threads, each keeping its own till the part is over: what watches the front
            // comes after them all, so it runs only then.
            repeat(1_000) {
                launch(Dispatchers.IO) {
                    if (made.underWay.value == 0) return@launch
                    taken.update { it + 1 }
                    while (made.underWay.value > 0 && !free.value) usleep(1_000u)
                }
            }
            // The part keeps one of its threads, these all the others: none is left till the part is over.
            withTimeoutOrNull(20.seconds) { taken.first { it >= IO_THREADS - 1 } }
            assertEquals(IO_THREADS - 1, taken.value, "threads of Dispatchers.IO taken beside the part's own")

            post(UIApplicationDidEnterBackgroundNotification)
            assertEquals(listOf("asked"), tasks)
            ends.value = true
            assertTrue(mainUntil(20.seconds) { tasks.size == 2 }, "$tasks")
            assertEquals(listOf("asked", "given back"), tasks)
            assertEquals(IO_THREADS - 1, taken.value, "a thread more was free, so the watch may have run while the part was under way")
        } finally {
            ends.value = true
            free.value = true
        }
    }

    /** KJB in front, sending Kit a song to [server], its last three parts under way. */
    private suspend fun lastParts(server: SongServer): IosHuddleGraph = sending(server).also {
        server.let.value = 2
        assertTrue(mainUntil(20.seconds) { server.begun.value == 5 }, "the last three")
    }

    @Test
    fun `the last part under way in the background is followed by the song's card before iOS's time is given back`() = runBlocking {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        lastParts(server)

        post(UIApplicationDidEnterBackgroundNotification)
        val left = TimeSource.Monotonic.markNow()
        server.let.value = 5
        assertTrue(mainUntil(20.seconds) { tasks.lastOrNull() == "given back" }, "${calls.value}")
        val took = left.elapsedNow()
        assertEquals(ENDED, sinceAsked().filterNot { it.startsWith("https://bucket.test/") })
        assertTrue(took < Huddle.UNDO_MS.milliseconds, "its hold ends as KJB leaves the front: $took")
    }

    @Test
    fun `a part that fails in the background is tried again before iOS's time is given back`() = runBlocking {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        lastParts(server)
        server.errors.value = 1
        post(UIApplicationDidEnterBackgroundNotification)
        server.let.value = Int.MAX_VALUE
        assertTrue(mainUntil(20.seconds) { tasks.size > 1 }, "${calls.value}")
        assertEquals(6, server.begun.value, "five parts, one of them twice")
        assertEquals(ENDED, sinceAsked().filterNot { it.startsWith("https://bucket.test/") })
    }

    @Test
    fun `a card without an answer in the background goes again before iOS's time is given back`() = runBlocking {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        lastParts(server)
        // At 0, 2, 4, 6 and 8 s, and Huddle's own at 5 s: more than a loop of a few tries outlasts.
        server.unanswered.value = 6
        post(UIApplicationDidEnterBackgroundNotification)
        server.let.value = Int.MAX_VALUE
        assertTrue(mainUntil(30.seconds) { tasks.size > 1 }, "${calls.value}")
        assertEquals(0, server.unanswered.value)
        assertEquals(ENDED, sinceAsked().filterNot { it.startsWith("https://bucket.test/") })
    }

    @Test
    fun `a card Kit's full mailbox refuses in the background is not tried again there and goes once KJB is opened`() = runBlocking<Unit> {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        val made = lastParts(server)
        server.refused.value = 1
        post(UIApplicationDidEnterBackgroundNotification)
        server.let.value = Int.MAX_VALUE
        assertTrue(mainUntil(20.seconds) { tasks.size > 1 }, "${calls.value}")
        assertEquals(ENDED, sinceAsked().filterNot { it.startsWith("https://bucket.test/") })
        assertEquals(1, made.huddle.state.first().outbox.size, "it waits")

        post(UIApplicationWillEnterForegroundNotification)
        assertTrue(mainUntil(20.seconds) { calls.value.count { it == "messages/send" } == 2 }, "${calls.value}")
        assertNotNull(withTimeoutOrNull(10.seconds) { made.huddle.state.first { it.outbox.isEmpty() } }, "it left")
    }

    @Test
    fun `a download's last part under way as KJB leaves the front is saved before iOS's time is given back`() = runBlocking {
        befriend()
        val bytes = audio(300_000)
        val server = friendsSong(bytes).apply { gives.value = false }
        val made = launch(started = true, http = server)
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI
        assertTrue(mainUntil(20.seconds) { server.begun.value == 1 }, "its one part is under way")

        post(UIApplicationDidEnterBackgroundNotification)
        assertEquals(listOf("asked"), tasks, "before iOS can stop KJB")
        server.gives.value = true
        assertTrue(mainUntil(20.seconds) { tasks.size > 1 }, "${calls.value}")
        assertEquals(listOf("asked", "https://bucket.test/0", "files/ack", "given back"), sinceAsked())
        assertEquals(FileStage.SAVED, made.files.incoming.value[FILE]?.stage)
        assertContentEquals(bytes, FileSystem.SYSTEM.read(folder / "Documents" / "Rook - Paper Lantern.mp3") { readByteArray() })
    }

    @Test
    fun `a part whose turn comes as KJB leaves the front does not begin`() = runBlocking {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        val made = sending(server)
        val before = made.front.subscriptionCount.value
        server.let.value = Int.MAX_VALUE
        // The main queue does not run here, as when it is busy leaving the front: the last two parts have to ask there.
        withTimeout(10.seconds) { server.up.first { it.size == 3 } }
        assertNull(withTimeoutOrNull(500) { server.begun.first { it > 3 } }, "none begins on what was said before")
        post(UIApplicationDidEnterBackgroundNotification)
        waiting(made, before, 2)
        assertEquals(3, server.begun.value)
        assertTrue(mainUntil { tasks.count { it == "asked" } == tasks.count { it == "given back" } }, "$tasks")

        post(UIApplicationWillEnterForegroundNotification)
        assertTrue(mainUntil(20.seconds) { "messages/send" in calls.value }, "${calls.value}")
        assertEquals((0 until 5).toSet(), server.up.value.keys)
    }

    @Test
    fun `the phone's own network is known once KJB is launched`() {
        val made = launch(paths = ::pathMonitor)
        assertTrue(mainUntil { made.network.value != FileNetwork.NONE })
    }

    @Test
    fun `iOS's time up gives it back at once and no more is asked for till KJB was in front`() = runBlocking {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        sending(server)
        post(UIApplicationDidEnterBackgroundNotification)
        expire()
        assertEquals(listOf("asked", "given back"), tasks)
        post(UIApplicationDidEnterBackgroundNotification)
        // Told on this queue, before it returns.
        assertEquals(listOf("asked", "given back"), tasks)

        post(UIApplicationWillEnterForegroundNotification)
        post(UIApplicationDidEnterBackgroundNotification)
        assertEquals(listOf("asked", "given back", "asked"), tasks)
    }

    @Test
    fun `iOS's time used up behind the front is asked for anew as the music played since stops`() = runBlocking {
        val answer = MutableStateFlow<HttpAnswer?>(SENT)
        // The song's parts are held till the end: with nothing under way, that alone would let KJB ask again.
        val server = SongServer(MINUTE.size.toLong(), let = 0)
        val player = playing(answer, server)
        post(UIApplicationDidEnterBackgroundNotification)
        answer.value = null
        player.setPlayWhenReady(false)
        assertTrue(mainUntil { tasks == listOf("asked") && answer.subscriptionCount.value > 0 }, "$tasks")
        expire()
        player.setPlayWhenReady(true)
        // Both: the engine runs before the song is heard, and Kit is told of a play that was.
        assertTrue(mainUntil { IosHuddleGraph.sounding.value && player.playing.value }, "not heard")
        assertEquals(listOf("asked", "given back"), tasks, "asked for while it plays")

        player.setPlayWhenReady(false)
        assertTrue(mainUntil { !IosHuddleGraph.sounding.value }, "its last sound is not out")
        assertEquals(listOf("asked", "given back", "asked"), tasks, "up before the music")
        answer.value = SENT
        assertTrue(mainUntil { nows.map { it.state } == listOf(NowState.PLAYING, NowState.PAUSED, NowState.PAUSED) }, "Kit heard ${told.value}")
        assertEquals(listOf("asked", "given back", "asked"), tasks, "given back with parts under way")
        server.let.value = 6
        assertTrue(mainUntil { tasks == listOf("asked", "given back", "asked", "given back") }, "$tasks")
    }

    @Test
    fun `iOS's time used up while music plays is asked for anew as it stops`() = runBlocking {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        sending(server)
        post(UIApplicationDidEnterBackgroundNotification)
        IosHuddleGraph.sounding.value = true
        expire()
        IosHuddleGraph.sounding.value = false
        assertEquals(listOf("asked", "given back", "asked"), tasks, "up while it played")
        server.let.value = 5
        assertTrue(mainUntil { tasks == listOf("asked", "given back", "asked", "given back") }, "$tasks")
    }

    @Test
    fun `music that plays and stops while iOS's time still runs asks for no other and ends none of it`() = runBlocking {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        sending(server)
        post(UIApplicationDidEnterBackgroundNotification)
        IosHuddleGraph.sounding.value = true
        assertEquals(listOf("asked"), tasks, "given back as the music starts")
        IosHuddleGraph.sounding.value = false
        assertEquals(listOf("asked"), tasks)
        server.let.value = 5
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "$tasks")
    }

    @Test
    fun `while music plays song files go on in the background and as it stops only what is under way`() = runBlocking {
        val server = SongServer(FIVE_PARTS.toLong(), let = 0)
        val made = sending(server)
        val before = made.front.subscriptionCount.value
        // As the player tells it, which never sees the graph.
        IosHuddleGraph.sounding.value = true
        post(UIApplicationDidEnterBackgroundNotification)
        server.let.value = 1
        assertTrue(mainUntil { server.begun.value == 4 }, "the next part goes")
        assertEquals(emptyList(), tasks)

        IosHuddleGraph.sounding.value = false
        // Before the next turn of the main queue: the player gives its own time back soon.
        assertEquals(listOf("asked"), tasks)
        server.let.value = 5
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "$tasks")
        waiting(made, before, 1)
        assertEquals(4, server.begun.value, "no new part in the background")
    }

    /** [library] with a song file under each of [names], each of other bytes, read. */
    private suspend fun songs(library: IosLibraryGraph, vararg names: String): List<Song> {
        for ((at, name) in names.withIndex()) FileSystem.SYSTEM.write(folder / "Documents" / "$name.mp3") { write(audio(300_000 + at)) }
        library.repository.refresh()
        return withTimeout(10.seconds) { library.repository.state.first { (it as? LibraryState.Ready)?.library?.songs?.size == names.size } as LibraryState.Ready }.library.songs
    }

    @Test
    fun `a Camp's songs go up beside three others again once KJB was killed`() = runBlocking {
        befriend()
        val library = library()
        val songs = songs(library, "Brass Kite", "Ember Gate", "Harbour Glass", "Low Tide", "Paper Lantern", "Salt Road")
        val server = SongServer(300_000, let = 0, files = (1..6).map { FILE.dropLast(1) + it })
        // No network: they wait in the book, the Camp's two last.
        val killed = graph(http = server, library = library)
        for (song in songs.take(4)) assertEquals(SendAnswer.SENT, killed.files.send(song, listOf("f-kit"), note = null))
        for (song in songs.drop(4)) assertTrue(killed.files.send(song.ref, listOf("f-kit"), campId = "k".repeat(22)))
        killed.close()

        val made = graph(http = server, library = library)
        made.network.value = FileNetwork.WIFI
        made.front.value = true
        // Three in all when the Camp's have no places of their own, two when Kit's do not go at all.
        assertTrue(mainUntil(20.seconds) { server.begun.value >= 5 }, "${server.begun.value} began")
        // A slow Mac can only let a wrong one pass here: SongFileJobsTest holds the bound.
        assertFalse(mainUntil(2.seconds) { server.begun.value > 5 }, "Kit's fourth waits for one of the three")
    }

    @Test
    fun `the songs a Camp needs go up in the order it plays them`() = runBlocking {
        // Kit's songs go up without an answer first; the Camp is Auk's, as Kit's KJB is too old for one.
        befriend(friends = listOf(kit, kit.copy(id = "f-auk", name = "Auk", outBox = "out-auk", inBox = "in-auk", joinId = "join-auk", self = "s-auk", level = Messages.LEVEL)))
        val library = library()
        val songs = songs(library, "Brass Kite", "Ember Gate", "Harbour Glass", "Low Tide", "Paper Lantern", "Salt Road", "Tide Bell", "Winter Field")
        val ids = (1..8).map { FILE.dropLast(1) + it }
        val server = SongServer(300_000, let = 0, files = ids)
        val made = graph(http = server, library = library, sockets = null)
        made.network.value = FileNetwork.WIFI
        made.front.value = true
        // The three places taken by others, then the Camp's own three: its last two wait.
        for (song in songs.take(3)) assertEquals(SendAnswer.SENT, made.files.send(song, listOf("f-kit"), note = null))
        assertTrue(mainUntil(20.seconds) { server.sent.value.size == 3 }, "${server.sent.value}")
        for (song in songs.subList(3, 6)) assertTrue(made.files.send(song.ref, listOf("f-kit"), campId = "k".repeat(22)))
        assertTrue(mainUntil(20.seconds) { server.sent.value.size == 6 }, "${server.sent.value}")
        assertEquals(ids.take(6).toSet(), server.sent.value.toSet())
        for (song in songs.drop(6)) assertTrue(made.files.send(song.ref, listOf("f-kit"), campId = "k".repeat(22)))

        val sent = Json.parseToJsonElement(FileSystem.SYSTEM.read(folder / "huddle" / "huddle-files.json") { readUtf8() }).jsonObject.getValue("sent").jsonArray
        assertEquals(ids, sent.map { it.jsonObject.getValue("fileId").jsonPrimitive.content }, "the book")
        val last = sent.last().jsonObject.getValue("hash").jsonPrimitive.content
        val boot = { sinceBootNanos() / 1_000_000 }
        made.camp.attach(FakePlayer(boot).apply { now = CampNow(CardSong("Paper Lantern", "Rook", null, 200_000), last, 0, true, emptyList(), readMs = boot(), queue = emptyList()) })
        assertTrue(made.camp.start(listOf("f-auk"), CampSettings()))
        // Time for the two to stand in line, which nothing tells of: too little would fail a right order below. Begun they would
        // show here, as parts begin on the main queue.
        assertFalse(mainUntil(10.seconds) { server.sent.value.size > 6 }, "the Camp's last two wait for one of its three places")
        // The three others' go, and one of the Camp's.
        server.let.value = 4
        assertTrue(mainUntil(20.seconds) { server.sent.value.size == 7 }, "${server.sent.value}")
        server.let.value = 5
        assertTrue(mainUntil(20.seconds) { server.sent.value.size == 8 }, "${server.sent.value}")
        assertEquals(listOf(ids[7], ids[6]), server.sent.value.takeLast(2), "the song playing, then the one sent before it")
    }

    /** Wren hosting a Camp of Kit and Auk with [settings], on the [graph]; the music is [player]'s. */
    private suspend fun camped(player: FakePlayer = FakePlayer({ sinceBootNanos() / 1_000_000 }), settings: CampSettings = CampSettings(), graph: () -> IosHuddleGraph): IosHuddleGraph {
        val friends = listOf("kit", "auk").map { kit.copy(id = "f-$it", name = it, outBox = "out-$it", inBox = "in-$it", joinId = "join-$it", self = "s-$it", level = Messages.LEVEL) }
        befriend(friends = friends)
        val made = graph()
        made.camp.attach(player.apply { now = CampNow(CardSong("Paper Lantern", "Rook", null, 200_000), "h-lantern", 0, true, emptyList(), readMs = sinceBootNanos() / 1_000_000, queue = emptyList()) })
        assertTrue(made.camp.start(friends.map { it.id }, settings))
        val campId = checkNotNull(made.camp.view.value.campId)
        friends.forEach { made.camp.received(it, Message.CampSignal("join-${it.name}", 0, campId, CampSignalType.JOIN)) }
        assertNotNull(withTimeoutOrNull(5_000) { made.camp.view.first { it.state?.members?.size == 2 } })
        return made
    }

    /** The iPhone's player over [library], [songs] unless given, heard on [output] or through [nodes], with [made]'s Camp and song files. */
    private fun player(
        made: IosHuddleGraph,
        songs: List<Song>,
        output: OfflineOutput? = null,
        attached: Boolean = true,
        settings: Settings = Settings(),
        // The songs here are of 8 s: "Skip short clips" would leave the library, and so the Camp, none.
        library: StateFlow<LibraryState> = MutableStateFlow(LibraryState.Ready(Library.of(songs, Settings(playback = PlaybackSettings(skipShortClips = false))))),
        nodes: ((String) -> Path?) -> NodeGraph = { AvNodeGraph(it, checkNotNull(output).engine, output::render1) },
        plays: PlayEvents = PlayEvents { IosHuddleGraph.played.trySend(it) },
        route: () -> OutputKey = { OutputKey(OutputKind.WIRED) },
    ): IosPlayerGraph {
        val books = object : BookStorage {
            override suspend fun load() = BookState()

            override suspend fun save(state: BookState) = true
        }
        val store = BookStore(books, made.scope)
        // No book plays here, so no file is read for chapters.
        return IosPlayerGraph(library = library, fileOf = libraries.single().source::fileOf, books = store, chapters = BookChapters(store, { _, _ -> null }, made.scope), settings = flowOf(settings), folder = folder, newNodes = nodes, newPhone = { PlayersPhone(route) }, shareablePlays = plays).also {
            // Closed after the test, also a failed one: its plays go to the next test's graph else.
            player = it
            if (attached) it.attach(made, flowOf(emptyList()))
            assertTrue(mainUntil(5.seconds) { it.core.ready.value }, "the queues read")
        }
    }

    /** The Camp's own card of the song it [brought], which has its name. */
    private suspend fun named(made: IosHuddleGraph) =
        made.files.received(kit, Message.Share("m2", 1_800_000_000_000, Card(CardKind.SONG, listOf(CardSong("Paper Lantern", "Rook", null, 200_000)), file = made.files.incoming.value.getValue(FILE).file.copy(campId = "camp-1"))))

    /** A graph that a Camp brought a song this phone's library lacks, [file], and that song, its [card] here or still to come ([named]). */
    private suspend fun brought(file: Path = fixture("first-44-mono.mp3"), card: Boolean = true, friend: Friend = kit, http: (SongServer) -> HttpPort = { it }, picture: (SongPicture) -> CoverFound<ByteArray>? = SongPicture::read): Pair<IosHuddleGraph, SongRef> {
        befriend(friends = listOf(friend))
        val bytes = FileSystem.SYSTEM.read(file) { readByteArray() }
        val hash = PayloadHash.of(file)?.let { ContentKeys().audio(it.format, it.sha256) } ?: "bytes:${bytes.size}:${bytes.toByteString().sha256().hex()}"
        val made = launch(started = true, http = http(friendsSong(bytes, hash = hash, ending = file.name.substringAfterLast('.'))), picture = picture)
        assertTrue(mainUntil(20.seconds) { FILE in made.files.incoming.value })
        if (card) named(made)
        val friends = made.files.incoming.value.getValue(FILE).file
        made.files.putIncoming(emptyList())
        made.files.fetch(friends, CampFetch.STREAM)
        assertTrue(mainUntil(20.seconds) { made.files.playable(hash) != null }, "${made.files.incoming.value}")
        return made to checkNotNull(made.files.playable(hash))
    }

    @Test
    fun `a queue read before Huddle's graph came has the song a Camp brought at its kept place once it did`() = runBlocking {
        val (made, song) = brought()
        val output = OfflineOutput()
        val player = player(made, emptyList(), output, attached = false)
        player.core.campWrite { it.playAlong(song, 100, QueueSource(SourceKind.CAMP, "camp-1", "Rook"), 1) }
        assertFalse(mainUntil(300.milliseconds) { player.engine.loaded.isNotEmpty() }, "found with no Huddle")
        player.attach(made, flowOf(emptyList()))
        assertTrue(mainUntil(5.seconds) { player.engine.loaded.size == 1 }, "not loaded")
        assertEquals(Triple(0, 100L, false), Triple(player.engine.index, player.engine.positionMs, player.engine.playWhenReady))
        val closed = player.close()
        assertTrue(mainUntil { closed.isCompleted })
        output.engine.stop()
    }

    @Test
    fun `a song only the Camp brought plays on after the Camp took it back through a pause a seek and a change of the queue`() = runBlocking {
        val (made, song) = brought()
        val output = OfflineOutput()
        val player = player(made, emptyList(), output)
        fun heard(what: String) = assertTrue(mainUntil(each = { output.render() }) { player.engine.isPlaying }, "not heard $what: ${player.engine.loaded}")

        player.core.campWrite { it.play(listOf(song), 0, QueueSource(SourceKind.CAMP, "camp-1", "Rook"), 1) }
        assertTrue(mainUntil { player.engine.loaded.size == 1 }, "not loaded")
        player.setPlayWhenReady(true)
        heard("in the Camp")
        assertTrue(mainUntil { made.playing.value }, "song files go on behind the sound")
        made.files.ended()
        assertTrue(mainUntil(20.seconds) { made.files.arriving.value.isEmpty() && made.files.file(song.path) == null }, "the Camp's copy goes: ${made.files.arriving.value}")

        player.core.change { book -> checkNotNull(book.addTo(checkNotNull(book.currentId), listOf(SongRef("kjb-docs:/Glass Kite.mp3")))).book }
        assertFalse(mainUntil(300.milliseconds) { player.engine.loaded.size != 1 }, "the song playing stays")
        player.setPlayWhenReady(false)
        player.setPlayWhenReady(true)
        heard("after a pause")
        player.seekTo(0)
        heard("after a seek")
        val closed = player.close()
        assertTrue(mainUntil { closed.isCompleted })
        output.engine.stop()
    }

    /** One more Camp song on this phone, without its file: gone from the book once a Camp's end is done with it. */
    private suspend fun IosHuddleGraph.oneMore(): String {
        val more = files.incoming.value.getValue(FILE).copy(fileId = FILE.dropLast(1) + "z", temporary = true)
        files.putIncoming(files.incoming.value.values + more)
        return more.fileId
    }

    @Test
    fun `a Camp's song is heard in one piece while Save keeps it and past the Camp's end and the copy kept is whole`() = runBlocking {
        val file = longSong(folder / "songs", "long-48000-0.wav")
        val (made, song) = brought(file)
        val output = OfflineOutput()
        val player = player(made, emptyList(), output)
        val kept = folder / "Documents" / "Rook - Paper Lantern.wav"
        // No more than [samples] in all, so a slow Mac does not play the song out meanwhile.
        fun heard(samples: Int, what: String, done: () -> Boolean = { true }) =
            assertTrue(mainUntil(20.seconds, each = { if (output.left.size < samples) output.render() }) { output.left.size >= samples && done() }, "$what, ${output.left.size} samples: ${made.files.incoming.value}")

        player.core.campWrite { it.play(listOf(song), 0, QueueSource(SourceKind.CAMP, "camp-1", "Rook"), 1) }
        assertTrue(mainUntil { player.engine.loaded.size == 1 }, "not loaded")
        player.setPlayWhenReady(true)
        heard(48_000, "in the Camp") { player.playing.value }
        val before = made.fileOf(song.path)
        val saving = CoroutineScope(Dispatchers.Default).async { made.files.keep(FILE) }
        heard(96_000, "not saved") { saving.isCompleted }
        assertEquals(KeepAnswer.SAVED, saving.await())
        assertEquals(FileSystem.SYSTEM.canonicalize(kept), made.fileOf(song.path))
        assertFalse(FileSystem.SYSTEM.exists(checkNotNull(before)), "the Camp's copy goes from under the player")
        assertContentEquals(FileSystem.SYSTEM.read(file) { readByteArray() }, FileSystem.SYSTEM.read(kept) { readByteArray() })

        val more = made.oneMore()
        made.files.ended()
        heard(144_000, "the Camp is not over") { more !in made.files.incoming.value }
        heard(192_000, "after the Camp") { player.playing.value }
        output.assertOneTone(output.span.first + 200..output.span.last - 200)
        assertEquals(listOf(kept.name), FileSystem.SYSTEM.list(folder / "Documents").map { it.name })

        player.setPlayWhenReady(false)
        player.setPlayWhenReady(true)
        assertTrue(mainUntil(each = { output.render() }) { player.engine.isPlaying }, "not heard after a pause")
        player.seekTo(0)
        assertTrue(mainUntil(each = { output.render() }) { player.engine.isPlaying }, "not heard after a seek")
        val closed = player.close()
        assertTrue(mainUntil { closed.isCompleted })
        output.engine.stop()
    }

    @Test
    fun `a member's player goes on with the Camp's song while Save keeps it and once they left and reads the copy kept from then on`() = runBlocking {
        val rook = kit.copy(level = Messages.LEVEL)
        befriend(friends = listOf(rook))
        val bytes = audio(300_000)
        val library = library()
        val made = launch(started = true, http = clocked(friendsSong(bytes)), library = library)
        assertTrue(mainUntil(20.seconds) { FILE in made.files.incoming.value && library.repository.state.value is LibraryState.Ready })
        val card = made.files.incoming.value.getValue(FILE)
        made.files.putIncoming(emptyList())
        val kept = folder / "Documents" / "Rook - Paper Lantern.mp3"
        val nodes = SlotEngineTest.FakeNodeGraph().apply { listOf("kjbfile://$FILE", "kjb-docs:/${kept.name}").forEach { formats[it] = SongFormat(48_000, 200 * 48_000) } }
        // The song plays by the phone's clock, as the Camp counts it.
        val began = TimeSource.Monotonic.markNow()
        var played = 0L
        fun goesOn() {
            val since = began.elapsedNow().inWholeMilliseconds - played
            played += since
            nodes.advance(since)
        }
        val stops = mutableListOf<Pair<Long, Long>>()
        var fileOf: (String) -> Path? = { null }
        val player = player(made, emptyList(), library = library.repository.state, nodes = {
            fileOf = it
            // Its place and clock are read as they are now, as AvNodeGraph's, never as old as this test's last turn.
            object : NodeGraph by nodes {
                override val nowNs: Long
                    get() {
                        goesOn()
                        return nodes.nowNs
                    }

                override fun lastRender(slot: Int): Render? {
                    goesOn()
                    return nodes.lastRender(slot)
                }

                override fun stop(slot: Int) {
                    goesOn()
                    nodes.earMs()?.let { place -> stops += Clock.System.now().toEpochMilliseconds() to place }
                    nodes.stop(slot)
                }
            }
        })
        var stopped = false
        var turned = TimeSource.Monotonic.markNow()
        val gaps = mutableListOf<Duration>()
        fun plays() {
            val gap = turned.elapsedNow()
            if (gap > 100.milliseconds) gaps += gap
            turned = TimeSource.Monotonic.markNow()
            goesOn()
            if (!player.playing.value) stopped = true
        }
        fun begun() = nodes.calls.filter { it.startsWith("schedule") || it.startsWith("play") || it.startsWith("stop") }

        val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"
        val at = Clock.System.now().toEpochMilliseconds()
        fun said() = "${nodes.calls}, ahead of the Camp by ${stops.map { (now, place) -> place - (now - at) }} ms as stopped, turns apart by $gaps"
        made.camp.received(rook, Message.CampSignal("i1", at, campId, CampSignalType.INVITE, song = card.song, startedAt = at))
        assertTrue(made.camp.join(campId))
        // As the switch in the Camp: Save is offered only where the host lets members keep its songs.
        made.camp.keep(false)
        made.camp.received(rook, Message.CampState("s1", at, campId, seq = 1, serverMs = at, positionMs = 0, playing = true, song = card.song, hash = card.file.hash, members = listOf(CampMember("Wren", CampMemberState.LISTENING, self = "s-wren"))))
        val share = Message.Share("m2", at, Card(CardKind.SONG, listOf(card.song), file = card.file.copy(campId = campId)))
        made.files.received(rook, share)
        made.camp.received(rook, share)
        assertTrue(mainUntil(30.seconds, each = ::plays) { player.playing.value }, "not heard in the Camp: ${made.camp.view.value}, ${made.files.incoming.value}")
        // The first look after it was put on may place it once more.
        var last = begun()
        var since = TimeSource.Monotonic.markNow()
        assertTrue(
            mainUntil(30.seconds, each = {
                plays()
                if (begun() != last) {
                    last = begun()
                    since = TimeSource.Monotonic.markNow()
                }
            }) { since.elapsedNow() > 4.seconds },
            "never in step: ${said()}",
        )
        assertEquals(CampPhase.LISTENING, made.camp.view.value.phase)
        assertTrue(made.files.incoming.value.getValue(FILE).temporary)

        stopped = false
        val saving = CoroutineScope(Dispatchers.Default).async { made.files.keep(FILE) }
        assertTrue(mainUntil(20.seconds, each = ::plays) { saving.isCompleted }, "not saved")
        assertEquals(KeepAnswer.SAVED, saving.await())
        assertTrue(mainUntil(20.seconds, each = ::plays) { (library.repository.state.value as? LibraryState.Ready)?.library?.songs?.size == 1 }, "the library lists it")
        // Several of the follower's looks, two of them late: a Mac may stand still.
        val saved = TimeSource.Monotonic.markNow()
        var stalls = 0
        assertFalse(
            mainUntil(4.seconds, turns = 0, each = {
                plays()
                if (stalls < 2 && saved.elapsedNow() > (500 + stalls * 900).milliseconds) {
                    stalls++
                    usleep(600_000u)
                }
            }) { stopped || begun() != last },
            "the song was cut by Save: ${said()}",
        )
        assertEquals(2, stalls)
        assertEquals(CampPhase.LISTENING, made.camp.view.value.phase)

        val more = made.oneMore()
        val leaving = CoroutineScope(Dispatchers.Default).async { made.camp.leave() }
        assertTrue(mainUntil(20.seconds, each = ::plays) { leaving.isCompleted && more !in made.files.incoming.value }, "not left: ${made.camp.view.value.phase}")
        assertTrue(leaving.await())
        assertFalse(mainUntil(1.seconds, turns = 0, each = ::plays) { stopped || begun() != last }, "the song was cut as they left: ${said()}")

        player.setPlayWhenReady(false)
        player.setPlayWhenReady(true)
        assertTrue(mainUntil(each = ::plays) { player.engine.isPlaying }, "not heard after a pause")
        assertTrue(begun().size > last.size, "opened anew")
        val path = checkNotNull(player.core.book.value.current?.current).song.path
        assertEquals(FileSystem.SYSTEM.canonicalize(kept), fileOf(path), path)
        assertContentEquals(bytes, FileSystem.SYSTEM.read(kept) { readByteArray() })
        val closed = player.close()
        assertTrue(mainUntil { closed.isCompleted })
    }

    @Test
    fun `the lock screen has the name and the cover of a song only the Camp brought from when Huddle came to after the Camp took it back`() = runBlocking {
        val (made, song) = brought(fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags/kelp-lighthouse-v24-ape.mp3")
        val output = OfflineOutput()
        val player = player(made, emptyList(), output, attached = false)
        player.core.campWrite { it.play(listOf(song), 0, QueueSource(SourceKind.CAMP, "camp-1", "Rook"), 1) }
        fun shown() = MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo
        assertFalse(mainUntil(300.milliseconds) { shown() != null }, "shown with no Huddle: ${shown()}")
        player.attach(made, flowOf(emptyList()))
        assertTrue(mainUntil { shown()?.get(MPMediaItemPropertyArtwork) != null }, "no cover: ${shown()}")
        val told = listOf(MPMediaItemPropertyTitle, MPMediaItemPropertyArtist, MPMediaItemPropertyArtwork).map { shown()?.get(it) }
        assertEquals(listOf<Any?>("Paper Lantern", "Rook"), told.take(2))
        player.setPlayWhenReady(true)
        assertTrue(mainUntil(each = { output.render() }) { player.engine.isPlaying }, "not heard: ${player.engine.loaded}")
        made.files.ended()
        assertTrue(mainUntil(20.seconds) { made.files.arriving.value.isEmpty() && made.files.file(song.path) == null }, "the Camp's copy goes: ${made.files.arriving.value}")
        player.setPlayWhenReady(false)
        assertEquals(told, listOf(MPMediaItemPropertyTitle, MPMediaItemPropertyArtist, MPMediaItemPropertyArtwork).map { shown()?.get(it) })
        val closed = player.close()
        assertTrue(mainUntil { closed.isCompleted })
        output.engine.stop()
    }

    @Test
    fun `a Camp's song whose name comes after it is on the lock screen by its name with nothing done to the player`() = runBlocking {
        val (made, song) = brought(card = false)
        val output = OfflineOutput()
        val player = player(made, emptyList(), output)
        player.core.campWrite { it.play(listOf(song), 0, QueueSource(SourceKind.CAMP, "camp-1", "Rook"), 1) }
        fun shown() = MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo?.let { listOf(it[MPMediaItemPropertyTitle], it[MPMediaItemPropertyArtist]) }
        assertTrue(mainUntil { shown() == listOf<Any?>("", null) }, "with no name yet: ${shown()}")
        named(made)
        // As each step of a live Camp asks for its song.
        assertEquals(song, made.files.playable(made.files.incoming.value.getValue(FILE).file.hash))
        assertTrue(mainUntil { shown() == listOf<Any?>("Paper Lantern", "Rook") }, "${shown()}")
        val closed = player.close()
        assertTrue(mainUntil { closed.isCompleted })
        output.engine.stop()
    }

    @Test
    fun `a Camp's song the library lacks is told to friends sharing with its length`() = runBlocking {
        val (made, song) = brought()
        val output = OfflineOutput()
        val begun = mutableListOf<PlayEvent.Started>()
        val player = player(made, emptyList(), output, plays = { if (it is PlayEvent.Started) begun += it })
        player.core.campWrite { it.play(listOf(song), 0, QueueSource(SourceKind.CAMP, "camp-1", "Rook"), 1) }
        assertTrue(mainUntil { player.engine.loaded.size == 1 }, "not loaded")
        player.setPlayWhenReady(true)
        assertTrue(mainUntil(each = { output.render() }) { player.engine.isPlaying }, "not heard")
        assertEquals(listOf(song to 200_000L), begun.map { it.song to it.durationMs }.distinct(), "friends sharing were told another length than its card's")
        val closed = player.close()
        assertTrue(mainUntil { closed.isCompleted })
        output.engine.stop()
    }

    @Test
    fun `a Camp of this phone's own queue tells its song and the player's Next moves it on for everyone`() = runBlocking {
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL)))
        val library = library()
        listOf("long-48000-0.wav", "long-44100-1.wav").forEach { longSong(folder / "Documents", it) }
        library.repository.refresh()
        val songs = withTimeout(10.seconds) { library.repository.state.first { (it as? LibraryState.Ready)?.library?.songs?.size == 2 } as LibraryState.Ready }.library.songs.map { it.copy(durationMs = 8_100) }.sortedByDescending { it.path }
        val server = SongServer(1)
        val made = graph(http = server, library = library)
        val output = OfflineOutput()
        val player = player(made, songs, output)
        player.core.switch { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        assertTrue(mainUntil { player.engine.loaded.size == 2 }, "not loaded")
        player.setPlayWhenReady(true)
        assertTrue(mainUntil(each = { output.render() }) { player.playing.value }, "not heard")
        assertTrue(mainUntil(each = { output.render() }) { made.playing.value }, "Huddle was not told")

        val started = CoroutineScope(Dispatchers.Default).async { made.camp.start(listOf(kit.id), CampSettings()) }
        val hashes = songs.map { checkNotNull(made.hashOf(it)) }
        assertTrue(mainUntil(20.seconds, each = { output.render() }) { started.isCompleted }, "the Camp's start never ends")
        assertTrue(started.await(), "no Camp starts from the song playing")
        assertTrue(mainUntil(each = { output.render() }) { made.camp.view.value.state?.hash == hashes[0] }, "${made.camp.view.value}")
        assertEquals(CampPhase.HOSTING, player.campView.phase)
        assertTrue(mainUntil(each = { output.render() }) { player.extras.ready.value }, "the extras read")
        player.extras.change { it.copy(speeds = mapOf(songs[1].path to Speed(1.5f))) }
        var fastest = 0f
        val shown = mutableSetOf<Double?>()
        fun look() {
            if (made.camp.view.value.phase != CampPhase.HOSTING) return
            fastest = maxOf(fastest, player.engine.speed)
            shown += (MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo?.get(MPNowPlayingInfoPropertyDefaultPlaybackRate) as? NSNumber)?.doubleValue
        }
        player.next()
        assertTrue(mainUntil(5.seconds, turns = 0, each = { output.render(); look() }) { made.camp.view.value.state?.hash == hashes[1] }, "${made.camp.view.value.state}")
        assertTrue(mainUntil(5.seconds, turns = 0, each = { output.render(); look() }) { player.core.book.value.current?.current?.song?.path == songs[1].path }, "not on the next song")
        look()
        // Its own speed is on once the Camp is over: the extras had it all along.
        val over = CoroutineScope(Dispatchers.Default).launch { made.camp.end() }
        assertTrue(mainUntil(10.seconds, each = ::look) { over.isCompleted && player.engine.speed == 1.5f }, "not at the song's own speed after the Camp")
        assertTrue(fastest in 0.8f..1.2f, "at $fastest in the Camp")
        assertEquals(setOf<Double?>(1.0), shown, "the lock screen's speed in the Camp, at $fastest")
        assertTrue(mainUntil { (MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo?.get(MPNowPlayingInfoPropertyDefaultPlaybackRate) as? NSNumber)?.doubleValue == 1.5 }, "the lock screen's speed after the Camp")
        val closed = player.close()
        assertTrue(mainUntil { closed.isCompleted })
        output.engine.stop()
    }

    @Test
    fun `a Camp starts where the output KJB plays on now is heard by its own My speaker is late`() = runBlocking {
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL)))
        val library = library()
        longSong(folder / "Documents", "long-48000-0.wav")
        library.repository.refresh()
        val song = withTimeout(10.seconds) { library.repository.state.first { (it as? LibraryState.Ready)?.library?.songs?.size == 1 } as LibraryState.Ready }.library.songs.single().copy(durationMs = 8_100)
        val made = graph(http = SongServer(1), library = library)
        val output = OfflineOutput()
        var route = OutputKey(OutputKind.WIRED)
        val buds = OutputKey(OutputKind.BLUETOOTH, "Harbour Buds")
        // Far more than a start takes: a slow Mac can only let a wrong one pass.
        val player = player(made, listOf(song), output, settings = Settings(camp = CampSettings(lateMs = mapOf(buds.id to LATE)))) { route }
        player.core.switch { it.play(listOf(song.ref), 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        assertTrue(mainUntil { player.engine.loaded.size == 1 }, "not loaded")
        player.setPlayWhenReady(true)
        player.seekTo(LATE.toLong())
        assertTrue(mainUntil(each = { output.render() }) { player.engine.isPlaying }, "not heard")
        route = buds
        player.states.outputChanged(lost = false)
        assertEquals(buds, player.output.value)

        // Nothing is rendered from here on: the player stays just past its place, however long the start takes.
        val before = sinceBootNanos() / 1_000_000
        val started = CoroutineScope(Dispatchers.Default).async { made.camp.start(listOf(kit.id), CampSettings()) }
        assertTrue(mainUntil(20.seconds) { started.isCompleted }, "the Camp's start never ends")
        assertTrue(started.await(), "no Camp starts from the song playing")
        assertTrue(mainUntil { made.camp.view.value.state != null && made.camp.serverNow() != null }, "${made.camp.view.value}")
        val state = checkNotNull(made.camp.view.value.state)
        val beganMs = state.serverMs - state.positionMs - (checkNotNull(made.camp.serverNow()) - (sinceBootNanos() / 1_000_000 - before))
        assertTrue(beganMs > -LATE / 2, "the song began $beganMs ms after the start was asked for")
        val closed = player.close()
        assertTrue(mainUntil { closed.isCompleted })
        output.engine.stop()
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `a friend request left from the KJB before is taken back once a locked phone's huddle json can be read`() = runBlocking<Unit> {
        befriend(invites = listOf(PendingInvite("pk", "sk", "t-auk", "o-auk", 1, forSelf = "s-auk", campId = "camp-1")))
        val file = folder / "huddle" / "huddle.json"
        chmod(file.toString(), 0u)
        val asked = MutableStateFlow<List<String>>(emptyList())
        val made = graph(http = HttpPort { request -> HttpAnswer.Unsent.also { asked.update { it + request.url.substringAfterLast("/api/v1/") } } })
        assertEquals(emptyList(), made.huddle.state.first().friends)
        // Time for a Camp that does not wait to look at the empty Huddle: too short lets it by, and never fails one that does.
        delay(1_000)
        assertFalse("invites/cancel" in asked.value)

        chmod(file.toString(), 0x180u) // 0600
        assertNotNull(withTimeoutOrNull(20_000) { asked.first { "invites/cancel" in it } })
    }

    @Test
    fun `a post that throws and work that fails end neither the other members' posts nor the Camp`() = runBlocking {
        val toAuk = MutableStateFlow(0)
        val threw = MutableStateFlow(0)
        val throws = MutableStateFlow(false)
        val ahead = 1_800_000_000_000_000_000 - sinceBootNanos()
        val http = object : HttpPort {
            override suspend fun exchange(request: HttpRequest): HttpAnswer {
                val body = request.body?.decodeToString().orEmpty()
                return when (request.url.substringAfterLast("/api/v1/")) {
                    "clock" -> HttpAnswer.Answered(200, emptyMap(), """{"now":${(ahead + sinceBootNanos()) / 1e6}}""".encodeToByteArray())
                    "messages/send" -> {
                        if (throws.value && "out-kit" in body) {
                            threw.update { it + 1 }
                            error("not a network error")
                        }
                        if ("out-auk" in body) toAuk.update { it + 1 }
                        HttpAnswer.Answered(201, emptyMap(), "{}".encodeToByteArray())
                    }
                    else -> HttpAnswer.Unsent
                }
            }
        }
        val made = camped { graph(http = http) }
        val now = checkNotNull(made.camp.serverNow())
        assertTrue(now - 1_800_000_000_000 in 0L..60_000L, "the server's time on the clock since boot: $now")

        made.scope.launch { error("not the Camp's") }.join()
        val (kit, auk) = made.huddle.state.first().friends
        val campId = made.camp.view.value.campId
        for (type in listOf(CampSignalType.STEP_OUT, CampSignalType.REJOIN)) {
            assertNotNull(withTimeoutOrNull(20_000) { made.camp.view.first { it.state?.members?.size == 2 } }, "Kit is in the Camp before ${type.name}")
            // What the join before sent to Auk is not taken for the answer to this.
            var before = toAuk.value
            while (withTimeoutOrNull(500) { toAuk.first { it != before } } != null) before = toAuk.value
            val thrown = threw.value
            throws.value = true
            made.camp.received(auk, Message.CampSignal("m-${type.name}", 0, campId, type))
            assertNotNull(withTimeoutOrNull(20_000) { threw.first { it > thrown } }, "a post to Kit throws after ${type.name}")
            assertNotNull(withTimeoutOrNull(20_000) { toAuk.first { it > before } }, "Auk hears the Camp after ${type.name}")
            // A post that throws counts as Kit gone, listed so from the Camp's next state on.
            assertNotNull(
                withTimeoutOrNull(20_000) {
                    while (made.camp.view.value.state?.members?.size != 1) {
                        made.camp.changed(player = false)
                        delay(200)
                    }
                },
                "Kit is out after ${type.name}",
            )
            throws.value = false
            made.camp.received(kit, Message.CampSignal("again-${type.name}", 0, campId, CampSignalType.JOIN))
        }
        assertEquals(CampPhase.HOSTING, made.camp.view.value.phase)
    }

    @Test
    fun `back from a freeze the Camp drops the socket it had`() = runBlocking<Unit> {
        val opened = MutableStateFlow(0)
        val dropped = MutableStateFlow(0)
        val sockets = SocketPort { _, _, _, _ ->
            opened.update { it + 1 }
            object : SocketLink {
                override fun send(text: String): Boolean = false

                override fun close(code: Int) = Unit

                override fun cancel() = dropped.update { it + 1 }
            }
        }
        val made = camped { graph(http = SongServer(1), sockets = sockets) }
        // More than one, should this Mac itself stand still for long enough to be a freeze.
        assertNotNull(withTimeoutOrNull(20_000) { opened.first { it > dropped.value } }, "the Camp holds the live link")
        val (links, drops) = opened.value to dropped.value

        // Again if need be: one that comes while a freeze of the Mac's own is still being settled drops nothing.
        assertNotNull(
            withTimeoutOrNull(20_000) {
                while (dropped.value == drops) {
                    made.camp.resumed()
                    delay(100)
                }
            },
            "the one it had is dropped",
        )
        assertNotNull(withTimeoutOrNull(20_000) { opened.first { it > links } }, "a new one opens")
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `a live Camp reads the server's clock afresh on a new network and on none lost or unchanged`() = runBlocking {
        val clocks = MutableStateFlow(0)
        val http = SongServer(1)
        val clocked = HttpPort { request ->
            if (request.url.endsWith("/clock")) {
                clocks.update { it + 1 }
                // With a fraction, as Huddle's own: whole ms contradict each other here, and each doubt asks for more, till the clock's room is spent.
                val at = sinceBootNanos()
                HttpAnswer.Answered(200, emptyMap(), "{\"now\":${1_800_000_000_000 + at / 1_000_000}.${(at % 1_000_000).toString().padStart(6, '0')}}".encodeToByteArray())
            } else {
                http.exchange(request)
            }
        }
        var tell: ((nw_path_t) -> Unit)? = null
        val made = camped {
            launch(http = clocked, paths = { heard ->
                tell = heard
                {}
            })
        }
        // No Mac has a mobile network: that one is a network lost.
        var here: nw_path_t = null
        var lost: nw_path_t = null
        val mobile = nw_path_monitor_create_with_type(nw_interface_type_cellular)
        nw_path_monitor_set_update_handler(mobile) { lost = it }
        nw_path_monitor_set_queue(mobile, dispatch_get_main_queue())
        nw_path_monitor_start(mobile)
        val end = pathMonitor { here = it }
        assertTrue(mainUntil { tell != null && here != null && lost != null }, "both networks told")
        nw_path_monitor_cancel(mobile)
        end()
        assertEquals(listOf(true, false), listOf(here, lost).map { nw_path_get_status(it) == nw_path_status_satisfied })

        // The samples so far, once none has come for a second: the later ones of a Camp come every 30 s.
        suspend fun quiet(): Int = withTimeout(20_000) {
            var so = clocks.value
            while (withTimeoutOrNull(1_000) { clocks.first { it != so } } != null) so = clocks.value
            so
        }
        val joined = quiet()
        val network = checkNotNull(tell)
        network(lost)
        assertEquals(joined, quiet(), "the network KJB started on")
        network(here)
        assertNotNull(withTimeoutOrNull(5_000) { clocks.first { it > joined } }, "a new network")
        val moved = quiet()
        network(here)
        network(lost)
        assertEquals(moved, quiet(), "the same one again and none")
        assertEquals(CampPhase.HOSTING, made.camp.view.value.phase)
    }

    /**
     * Live links to a server that never answers, open once [opens] says so; each cancel is told in [calls], and each close, done
     * with no answer once [closes] says so. The first cancel's time is kept in [dropped], and [atDrop] is done first in it.
     */
    private inner class LiveLinks : SocketPort {
        val opening = MutableStateFlow(0)
        val opens = MutableStateFlow(true)
        val opened = MutableStateFlow(0)
        val closes = MutableStateFlow(false)
        val dropped = MutableStateFlow<TimeSource.Monotonic.ValueTimeMark?>(null)
        var atDrop: () -> Unit = {}
        private val server = CoroutineScope(Dispatchers.Default)

        override fun open(url: String, headers: Map<String, String>, subprotocol: String, events: SocketEvents): SocketLink = object : SocketLink {
            override fun send(text: String): Boolean = true

            override fun close(code: Int) {
                val link = this
                calls.update { it + "close $code" }
                server.launch {
                    closes.first { it }
                    events.failed(link, null, null)
                }
            }

            override fun cancel() {
                if (dropped.compareAndSet(null, TimeSource.Monotonic.markNow())) atDrop()
                calls.update { it + "cancel" }
            }
        }.also { link ->
            opening.update { it + 1 }
            server.launch {
                opens.first { it }
                events.opened(link)
                opened.update { it + 1 }
            }
        }
    }

    @Test
    fun `the live link closes at once as KJB leaves the front in time asked of iOS till that is done`() = runBlocking {
        befriend()
        val links = LiveLinks()
        launch(started = true, sockets = links)
        assertTrue(mainUntil { links.opened.value > 0 }, "no live link")

        post(UIApplicationDidEnterBackgroundNotification)
        assertEquals(listOf("asked"), tasks, "before iOS can stop KJB")
        assertTrue(mainUntil { "close 1000" in calls.value }, "${calls.value}")
        assertFalse(mainUntil(500.milliseconds) { tasks.size > 1 }, "given back before the close is done")
        links.closes.value = true
        assertTrue(mainUntil(2.seconds) { tasks == listOf("asked", "given back") }, "$tasks")
    }

    @Test
    fun `a live link whose close is never done keeps iOS's time for three seconds and then gives it back`() = runBlocking {
        befriend()
        val links = LiveLinks()
        launch(started = true, sockets = links)
        assertTrue(mainUntil { links.opened.value > 0 }, "no live link")

        val left = TimeSource.Monotonic.markNow()
        post(UIApplicationDidEnterBackgroundNotification)
        assertTrue(mainUntil(10.seconds) { tasks == listOf("asked", "given back") }, "$tasks")
        val took = left.elapsedNow()
        assertTrue(took >= 3.seconds, "after $took")
    }

    @Test
    fun `a live link still opening as KJB leaves the front keeps iOS's time and is dropped if it is not open in it`() = runBlocking {
        befriend()
        val links = LiveLinks()
        links.opens.value = false
        launch(started = true, sockets = links)
        assertTrue(mainUntil { links.opening.value > 0 }, "no live link")

        leftOpening(links)
    }

    @Test
    fun `a live link still opening that two closers drop at once is dropped by each once and no more`() = runBlocking {
        befriend()
        val links = LiveLinks()
        links.opens.value = false
        val made = launch(started = true, sockets = links)
        assertTrue(mainUntil { links.opening.value > 0 }, "no live link")
        // The graph has heard that the socket is held, so it hears it let go too.
        mainTurn()
        val link = assertNotNull(made.link.value)
        // The second closer begins on the main queue after this, and finds the link as if it had looked just before the first dropped it.
        scope.launch(Dispatchers.Main) { usleep(200_000u) }
        links.atDrop = { made.link.value = link }

        leftOpening(links)
    }

    /** KJB leaves the front with its one link of [links] still opening: closed, dropped 3 s later at the soonest, then left alone. */
    private fun leftOpening(links: LiveLinks) {
        val left = TimeSource.Monotonic.markNow()
        post(UIApplicationDidEnterBackgroundNotification)
        assertEquals(listOf("asked"), tasks, "before iOS can stop KJB")
        assertTrue(mainUntil(20.seconds) { tasks == listOf("asked", "given back") }, "$tasks")
        val took = assertNotNull(links.dropped.value, "not dropped") - left
        assertTrue(took >= 3.seconds, "dropped after $took")
        assertFalse(mainUntil(500.milliseconds) { "cancel" in calls.value.takeLastWhile { it != "given back" } }, "dropped after iOS's time")
        assertEquals(1, links.opening.value, "links opened")
        // Two closers, the notice of leaving and the socket let go, may both drop it: the second cancel does nothing.
        val told = calls.value.filter { it == "close 1000" || it == "cancel" }
        assertTrue(told == listOf("close 1000", "cancel") || told == listOf("close 1000", "cancel", "cancel"), "$told")
    }

    @Test
    fun `a live link dropped before KJB leaves the front asks iOS for no time`() = runBlocking {
        befriend()
        val links = LiveLinks()
        val made = launch(started = true, sockets = links)
        // The server never said ready.
        assertTrue(mainUntil(30.seconds) { "cancel" in calls.value }, "not dropped")

        post(UIApplicationDidEnterBackgroundNotification)
        // Only a Mac that stalls has a new link here: the next try is half a second later at the soonest.
        assertTrue(tasks.isEmpty() || links.opening.value > 1, "$tasks")
        assertTrue(mainUntil(20.seconds) { made.link.value == null }, "a dropped link is left")
    }

    @Test
    fun `a live Camp keeps the live link behind the front and its end closes it in time asked of iOS`() = runBlocking {
        val links = LiveLinks()
        val made = camped { launch(started = true, http = SongServer(1), sockets = links) }
        assertTrue(mainUntil { made.front.value && links.opened.value > 0 }, "no live link")

        post(UIApplicationDidEnterBackgroundNotification)
        assertFalse(mainUntil(1.seconds) { "close 1000" in calls.value }, "closed under a live Camp")
        assertEquals(emptyList(), tasks)

        val ending = scope.launch { made.camp.end() }
        assertTrue(mainUntil { "close 1000" in calls.value && tasks == listOf("asked") }, "${calls.value}")
        links.closes.value = true
        assertTrue(mainUntil(2.seconds) { tasks == listOf("asked", "given back") }, "$tasks")
        assertTrue(mainUntil { ending.isCompleted }, "the Camp's end")
        assertEquals(CampPhase.ENDED, made.camp.view.value.phase)
    }

    /** Wren listening in Kit's Camp, KJB in front over [http] and [links]. */
    private suspend fun listening(http: HttpPort, links: LiveLinks): IosHuddleGraph {
        val host = kit.copy(level = Messages.LEVEL, self = "s-kit")
        befriend(friends = listOf(host))
        val made = launch(started = true, http = http, sockets = links)
        val campId = "k".repeat(22)
        val song = CardSong("Paper Lantern", "Rook", null, 200_000)
        val at = Clock.System.now().toEpochMilliseconds()
        made.camp.received(host, Message.CampSignal("invite", at, campId, CampSignalType.INVITE, song = song, startedAt = at, join = CampJoin.FREE))
        assertTrue(made.camp.join(campId))
        assertTrue(mainUntil { made.camp.serverNow() != null }, "no server's clock")
        val state = Message.CampState("state", at, campId, seq = 1, serverMs = checkNotNull(made.camp.serverNow()), positionMs = 0, playing = true, song = song, hash = "h-lantern", members = listOf(CampMember("Wren", CampMemberState.LISTENING, self = "s-wren")), join = CampJoin.FREE)
        made.camp.received(host, state)
        assertTrue(mainUntil { made.front.value && links.opened.value > 0 && made.camp.view.value.phase == CampPhase.LISTENING }, "${made.camp.view.value}")
        return made
    }

    @Test
    fun `a Camp in a call that outlives KJB's time closes the live link in time asked of iOS and has a new one once the call is over`() = runBlocking {
        val links = LiveLinks()
        val graph = listening(SongServer(1), links)
        val out = OfflineOutput().also { output = it }
        val made = player(graph, emptyList(), out).also { player = it }
        val opened = links.opened.value
        post(UIApplicationDidEnterBackgroundNotification)
        assertTrue(mainUntil { IosHuddleGraph.sounding.value }, "not held in the Camp's silence")
        made.states.interruptionBegan(outputLost = false)
        assertFalse(mainUntil(1.seconds) { "close 1000" in calls.value }, "closed in the call's first moments")
        assertEquals(emptyList(), tasks)

        playersMs = PhoneStates.TASK_SPARE_MS
        assertTrue(mainUntil { PLAYER_DONE in calls.value }, "the player keeps its own time")
        assertEquals(listOf("asked", PLAYER_DONE), calls.value.filter { it == "asked" || it == PLAYER_DONE }, "asked for before the player gives its own time back")
        links.closes.value = true
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "$tasks")
        assertTrue("close 1000" in calls.value)
        checkNotNull(graph.socket).networkChanged()
        assertFalse(mainUntil(1.seconds) { links.opened.value > opened }, "a new network alone opens none")

        made.states.interruptionEnded(mayResume = true)
        assertTrue(mainUntil { links.opened.value > opened }, "no new link")
        assertEquals(CampPhase.LISTENING, graph.camp.view.value.phase)
    }

    @Test
    fun `the last word of a member who leaves behind the front has iOS's time till the server has it`() = runBlocking {
        val links = LiveLinks()
        val server = SongServer(1)
        val answers = MutableStateFlow(true)
        val waiting = MutableStateFlow(0)
        val http = HttpPort { request ->
            if (request.url.endsWith("/messages/send") && !answers.value) {
                waiting.update { it + 1 }
                answers.first { it }
            }
            server.exchange(request)
        }
        val made = listening(http, links)
        post(UIApplicationDidEnterBackgroundNotification)
        answers.value = false
        val leaving = scope.launch { made.camp.leave() }
        assertTrue(mainUntil { made.camp.view.value.phase == CampPhase.LEFT && waiting.value > 0 && "close 1000" in calls.value && tasks == listOf("asked") }, "${calls.value}")
        links.closes.value = true
        assertFalse(mainUntil(1.seconds) { tasks.size > 1 }, "given back before Kit's mailbox has it")
        answers.value = true
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "$tasks")
        assertTrue(mainUntil { leaving.isCompleted })
    }

    /** All that waits on the main queue now has run after this. */
    private fun mainTurn() {
        val turn = scope.launch(Dispatchers.Main) {}
        assertTrue(mainUntil { turn.isCompleted }, "the main queue stands")
    }

    private val paper = CardSong("Paper Lantern", "Rook", null, 200_000)
    private val campInvite = Message.CampSignal("m2", 1_800_000_000_000, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.INVITE, song = paper, startedAt = 1_800_000_000_000, join = CampJoin.INVITE)
    private val openInvite = campInvite.copy(id = "m4", campId = "Y2FtcC10d28tMTIzNDU2Nw", join = CampJoin.FREE)
    private val want = Message.CampSignal("m5", 1_800_000_000_000, null, CampSignalType.WANT, song = paper)

    /** KJB's own notifications, as they were asked for. */
    private class Notices : OwnNotices {
        val asked = mutableListOf<String>()

        /** What the next notice's words wait for. */
        var making: CompletableDeferred<Unit>? = null

        /** How many notices' words were made. */
        var worded = 0

        override suspend fun words(notice: PushNotice): Pair<String, String> {
            making.also { making = null }?.await()
            worded++
            return when (notice) {
                is PushNotice.CampStarted -> "${notice.name} starts" to notice.song.title
                is PushNotice.CardSent -> "${notice.name} sends" to notice.card.songs.first().title
                is PushNotice.SongAsked -> "${notice.name} ${if (notice.copy) "wants" else "asks"}" to notice.song.title
            }
        }

        override fun sent(title: String, body: String) {
            asked += "$title $body"
        }

        override fun inviteOver() {
            asked += "invite over"
        }

        override fun knocked() {
            asked += "knocked"
        }

        override fun knockOver() {
            asked += "knock over"
        }

        override fun opened() {
            asked += "opened"
        }
    }

    /**
     * Friends' messages as a KJB over [library] with [settings] reads them behind the front, the process's own once [launched],
     * and what it asks of its notifications, given to it at once, or, not [shown], by [show].
     */
    private inner class Reads(library: IosLibraryGraph, settings: Settings = Settings(), shown: Boolean = true, launched: Boolean = false) {
        private var answer = """{"now":1800000000000,"mailboxes":[]}"""
        private var place = 0
        private val http = HttpPort { if (it.url.endsWith("messages/inbox")) HttpAnswer.Answered(200, emptyMap(), answer.encodeToByteArray()) else online.exchange(it) }
        val notices = Notices()
        val made = if (launched) launch(http = http, library = library) else graph(http = http, library = library, sockets = null, settings = settings)

        init {
            // Its first word, of knocks, is no message's.
            if (shown) show()
        }

        /** What KJB asks for as its notifications are given. */
        fun show(): List<String> {
            notices.asked.clear()
            made.show(notices)
            mainTurn()
            return notices.asked.toList()
        }

        /** What Kit's [next] asks for, with [then] before the main queue's turn. */
        suspend fun asksFor(next: Message, then: () -> Unit = {}): List<String> = asksFor(inbox(next, ++place), then)

        /** What the server's [inbox] asks for. */
        suspend fun asksFor(inbox: String, then: () -> Unit = {}): List<String> {
            answer = inbox
            notices.asked.clear()
            assertTrue(made.huddle.sync())
            then()
            mainTurn()
            return notices.asked.toList()
        }
    }

    @Test
    fun `behind the front KJB itself shows that a friend's card or invite or ask came and in front it does not`() = runBlocking {
        val card = Message.Share("m1", 1_800_000_000_000, Card(CardKind.SONG, listOf(paper)))
        val ask = Message.CampSignal("m3", 1_800_000_000_000, null, CampSignalType.RESEND, song = paper, hash = "audio-mp3:" + "a1".repeat(32), fileId = FILE)
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL)))
        val reads = Reads(library())

        assertEquals(listOf("Kit sends Paper Lantern"), reads.asksFor(card), "a card")
        assertEquals(listOf("Kit starts Paper Lantern"), reads.asksFor(campInvite), "an invite")
        assertEquals(listOf("Kit asks Paper Lantern"), reads.asksFor(ask), "an ask")
        assertEquals(emptyList(), reads.asksFor(openInvite), "an open Camp's with that setting off")
        assertEquals(emptyList(), reads.asksFor(want), "a want not kept to choose")
        val file = SongFile("audio-mp3:" + "a1".repeat(32), "mp3", FILE, "kjb-huddle.test", 100, 1, 4_000_000_000_000, HuddleCrypto.encode(ByteArray(32)), HuddleCrypto.encode(ByteArray(32)))
        assertEquals(emptyList(), reads.asksFor(card.copy(id = "m9", card = card.card.copy(file = file.copy(campId = campInvite.campId)))), "a Camp's own song file")
        assertEquals(emptyList(), reads.asksFor(card.copy(id = "m6")) { reads.made.front.value = true }, "KJB opened before it shows")
        reads.made.front.value = true
        assertEquals(emptyList(), reads.asksFor(card.copy(id = "m7")), "in front")
        assertEquals(emptyList(), reads.asksFor(card.copy(id = "m8")) { reads.made.front.value = false }, "read in front and KJB left before it shows")
    }

    @Test
    fun `a card read behind the front before KJB's screen is made is shown once it is`() = runBlocking {
        val card = Message.Share("m1", 1_800_000_000_000, Card(CardKind.SONG, listOf(paper)))
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL)))
        val reads = Reads(library(), shown = false)
        assertEquals(emptyList(), reads.asksFor(card), "nothing to show it with")
        // In either order: each is a turn of its own on the main queue.
        assertEquals(listOf("Kit sends Paper Lantern", "knock over"), reads.show().sorted())
    }

    @Test
    fun `a card read behind the front is not shown once KJB is opened before its screen is made`() = runBlocking {
        val card = Message.Share("m1", 1_800_000_000_000, Card(CardKind.SONG, listOf(paper)))
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL)))
        val reads = Reads(library(), shown = false)
        assertEquals(emptyList(), reads.asksFor(card), "nothing to show it with")
        reads.made.front.value = true
        assertEquals(listOf("opened", "knock over"), reads.show())
    }

    @Test
    fun `behind the front KJB itself shows a friend's ask for your copy and an open Camp where the settings say so`() = runBlocking {
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL)))
        val library = library { it.copy(artist = "Rook", durationMs = 200_000) }
        FileSystem.SYSTEM.write(folder / "Documents" / "Paper Lantern.mp3") { write(audio(100)) }
        library.repository.refresh()
        withTimeout(10.seconds) { library.repository.state.first { (it as? LibraryState.Ready)?.library?.songs?.singleOrNull()?.artist == "Rook" } }
        val reads = Reads(library, Settings(huddle = HuddleSettings(openCamps = true)))

        assertEquals(listOf("Kit wants Paper Lantern"), reads.asksFor(want), "a want kept to choose: ${reads.made.files.asks.value}")
        assertEquals(listOf("Kit starts Paper Lantern"), reads.asksFor(openInvite), "an open Camp's with that setting on")
    }

    @Test
    fun `behind the front KJB's own notification names a friend as you call them`() = runBlocking {
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL, rename = "Auk")))
        assertEquals(listOf("Auk starts Paper Lantern"), Reads(library()).asksFor(campInvite))
    }

    @Test
    fun `of two messages behind the front the newer one shows last also when the older one's words take longer`() = runBlocking {
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL)))
        val reads = Reads(library())
        val making = CompletableDeferred<Unit>()
        reads.notices.making = making
        assertEquals(emptyList(), reads.asksFor(campInvite), "its words are not there yet")
        assertEquals(emptyList(), reads.asksFor(Message.Share("m1", 1_800_000_000_000, Card(CardKind.SONG, listOf(paper)))), "the older one is not shown yet")
        making.complete(Unit)
        mainTurn()
        assertTrue(mainUntil { reads.notices.asked.size == 2 }, "${reads.notices.asked}")
        assertEquals(listOf("Kit starts Paper Lantern", "Kit sends Paper Lantern"), reads.notices.asked.toList())
    }

    @Test
    fun `KJB opened while a notification's words are made shows none`() = runBlocking {
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL)))
        val reads = Reads(library())
        val making = CompletableDeferred<Unit>()
        reads.notices.making = making
        assertEquals(emptyList(), reads.asksFor(campInvite), "its words are not there yet")
        reads.made.front.value = true
        making.complete(Unit)
        assertTrue(mainUntil { reads.notices.worded == 1 }, "its words are not made")
        mainTurn()
        assertEquals(emptyList(), reads.notices.asked.toList())
    }

    @Test
    fun `of two friends' messages in one read behind the front the newer one shows last whichever friend is first`() = runBlocking {
        val rook = kit.copy(id = "f-rook", name = "Rook", outBox = "out-rook", inBox = "in-rook", joinId = "join-rook")
        befriend(friends = listOf(kit, rook).map { it.copy(level = Messages.LEVEL) })
        val card = Message.Share("m1", 1_800_000_000_000, Card(CardKind.SONG, listOf(paper)))
        val reads = Reads(library())
        assertEquals(listOf("Rook sends Paper Lantern", "Kit starts Paper Lantern"), reads.asksFor(inbox(Triple("in-kit", campInvite, 8), Triple("in-rook", card, 7))))
        assertEquals(listOf("Kit sends Paper Lantern", "Rook sends Paper Lantern"), reads.asksFor(inbox(Triple("in-kit", card.copy(id = "m2b"), 9), Triple("in-rook", card.copy(id = "m3b"), 10))))
    }

    @Test
    fun `behind the front a Camp's end takes its own invite away and nothing else`() = runBlocking {
        val end = campInvite.copy(id = "m10", type = CampSignalType.END, song = null, startedAt = null)
        val card = Message.Share("m1", 1_800_000_000_000, Card(CardKind.SONG, listOf(paper)))
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL)))
        val reads = Reads(library())

        assertEquals(emptyList(), reads.asksFor(end), "none shown")
        assertEquals(listOf("Kit starts Paper Lantern"), reads.asksFor(campInvite))
        assertEquals(emptyList(), reads.asksFor(end.copy(id = "m11", campId = openInvite.campId)), "another Camp's")
        assertEquals(listOf("invite over"), reads.asksFor(end.copy(id = "m12")), "this one's")
        assertEquals(emptyList(), reads.asksFor(end.copy(id = "m15")), "what shows since is not its own")
        assertEquals(listOf("Kit starts Paper Lantern"), reads.asksFor(campInvite.copy(id = "m13")))
        assertEquals(listOf("Kit sends Paper Lantern"), reads.asksFor(card), "in the invite's place")
        assertEquals(emptyList(), reads.asksFor(end.copy(id = "m14")), "the card stays")
    }

    @Test
    fun `a Camp's end takes nothing away once KJB was opened after its invite`() = runBlocking {
        val end = campInvite.copy(id = "m10", type = CampSignalType.END, song = null, startedAt = null)
        befriend(friends = listOf(kit.copy(level = Messages.LEVEL)))
        val reads = Reads(library(), launched = true)
        assertTrue(mainUntil { startedAsked == 1 }, "the front rule is installed")

        assertEquals(listOf("Kit starts Paper Lantern"), reads.asksFor(campInvite))
        reads.made.front.value = true
        assertEquals("opened", reads.show().first())
        reads.made.front.value = false
        assertEquals(emptyList(), reads.asksFor(end), "its screen made in front")

        // Last, as KJB in front reads by itself.
        assertEquals(listOf("Kit starts Paper Lantern"), reads.asksFor(campInvite.copy(id = "m11")))
        post(UIApplicationWillEnterForegroundNotification)
        assertTrue(mainUntil { reads.made.front.value }, "not in front")
        post(UIApplicationDidEnterBackgroundNotification)
        assertTrue(mainUntil { !reads.made.front.value }, "still in front")
        assertEquals(emptyList(), reads.asksFor(end.copy(id = "m12")), "back in front")
    }

    @Test
    fun `a notice of a knock that a KJB iOS ended left behind goes as KJB starts behind the front`() = runBlocking {
        befriend()
        val notices = Notices()
        graph(sockets = null).show(notices)
        mainTurn()
        assertEquals(listOf("knock over"), notices.asked.toList())
    }

    @Test
    fun `behind the front KJB itself shows that a friend asks to join the Camp till none does or KJB is opened`() = runBlocking {
        val made = camped { launch(started = true, http = SongServer(1)) }
        val (first, second) = made.huddle.state.first().friends
        val notices = Notices()
        suspend fun <T> does(what: suspend () -> T): T {
            val done = scope.async { what() }
            assertTrue(mainUntil { done.isCompleted }, "not done")
            return done.await()
        }
        fun told(vararg words: String, why: String) {
            mainTurn()
            assertEquals(words.toList(), notices.asked.toList(), why)
            notices.asked.clear()
        }
        // In place of the Camp they are in, one that friends ask to join.
        does { made.camp.end() }
        assertTrue(does { made.camp.start(emptyList(), CampSettings(join = CampJoin.ASK)) }, "no Camp")
        val campId = made.camp.view.value.campId
        suspend fun knock(friend: Friend) = does { made.camp.received(friend, Message.CampSignal("knock-${Random.nextInt()}", 0, campId, CampSignalType.JOIN)) }
        assertTrue(mainUntil { made.front.value }, "KJB never came to the front")
        made.show(notices)
        told("opened", "knock over", why = "started in front")

        knock(first)
        told(why = "in front KJB asks by itself")
        post(UIApplicationDidEnterBackgroundNotification)
        told(why = "KJB left with that ask unanswered: it was seen")
        knock(second)
        told("knocked", why = "another friend asks")
        does { made.camp.letIn(second.id, false) }
        told(why = "the first still asks")
        does { made.camp.letIn(first.id, false) }
        told("knock over", why = "both answered")
        knock(first)
        told("knocked", why = "behind the front")
        knock(first)
        told(why = "the same ask once")

        post(UIApplicationWillEnterForegroundNotification)
        told("opened", why = "KJB opened")
        post(UIApplicationDidEnterBackgroundNotification)
        told(why = "left again, not answered")
        made.show(notices)
        told("knocked", why = "given while a friend asks")
        does { made.camp.end() }
        told("knock over", why = "the Camp ended")
    }

    /** What Kit's KJB got, in order. */
    private val told = MutableStateFlow<List<Message>>(emptyList())
    private val nows: List<Message.Now> get() = told.value.filterIsInstance<Message.Now>()

    /** Huddle's server for what Kit is told: each message waits while [answer] is null. Song files are [files]'. */
    private fun kits(answer: StateFlow<HttpAnswer?> = MutableStateFlow(SENT), files: HttpPort? = null) = object : HttpPort {
        override suspend fun exchange(request: HttpRequest): HttpAnswer {
            if (!request.url.endsWith("/messages/send")) return files?.takeIf { request.method == "PUT" || "/files/" in request.url }?.exchange(request) ?: HttpAnswer.Unsent
            val given = answer.filterNotNull().first()
            if (given == SENT) {
                val data = Json.parseToJsonElement(checkNotNull(request.body).decodeToString()).jsonObject.getValue("data").jsonPrimitive.content
                val opened = checkNotNull(HuddleCrypto.open(key, checkNotNull(HuddleCrypto.decode(data)), kit.outBox.encodeToByteArray()))
                told.update { it + checkNotNull(Messages.decode(opened)) }
            }
            return given
        }
    }

    /** A library of [file] alone, by default no song's bytes, called [name], and its song. */
    private suspend fun lantern(file: ByteArray = audio(100), name: String = "Paper Lantern.mp3", settings: Settings = Settings()): Pair<IosLibraryGraph, SongRef> {
        befriend()
        val library = library(settings = settings)
        FileSystem.SYSTEM.write(folder / "Documents" / name) { write(file) }
        library.repository.refresh()
        return library to song(library).ref
    }

    /** Play [id] of [song], as the player's own tells it: where it is, [heardMs] after it began at [began]. */
    private fun plays(id: Long, song: SongRef, began: Long, heardMs: Long, playing: Boolean = true) {
        if (heardMs == 0L) IosHuddleGraph.played.trySend(PlayEvent.Started(id, song, began, 200_000))
        IosHuddleGraph.played.trySend(PlayEvent.Position(id, song, began + heardMs, heardMs, playing))
    }

    @Test
    fun `Kit is told what the player plays also of a Play before the graph is made and nothing once you listen privately or stop sharing`() = runBlocking {
        val (library, song) = lantern()
        favourites = listOf(song)
        val began = Clock.System.now().toEpochMilliseconds()
        plays(1, song, began, 0)
        assertNull(IosHuddleGraph.made)
        val made = launch(http = kits(), library = library)
        assertTrue(mainUntil { nows.isNotEmpty() }, "Kit heard ${told.value}")
        assertEquals(Triple("Paper Lantern", NowState.PLAYING, true), nows.single().let { Triple(it.song.title, it.state, it.favourite) })
        plays(1, song, began, SharedPlays.SHARE_AFTER_MS)
        assertTrue(mainUntil { told.value.any { it is Message.Play } }, "the play is not shared")
        assertEquals(Triple("Paper Lantern", began, true), told.value.filterIsInstance<Message.Play>().single().let { Triple(it.song.title, it.at, it.favourite) })

        assertTrue(made.huddle.listenPrivately(HuddleState.FOREVER))
        assertTrue(mainUntil { nows.last().state == NowState.STOPPED }, "Kit still sees it play")
        val before = told.value
        plays(2, song, began + 60_000, 0)
        plays(2, song, began + 60_000, SharedPlays.SHARE_AFTER_MS)
        assertFalse(mainUntil(2.seconds) { told.value != before }, "told while you listen privately: ${told.value}")

        assertTrue(made.huddle.listenPrivately(null))
        assertTrue(made.huddle.sharePlays(kit.id, false))
        plays(3, song, began + 120_000, 0)
        plays(3, song, began + 120_000, SharedPlays.SHARE_AFTER_MS)
        assertFalse(mainUntil(2.seconds) { told.value != before }, "told though you stopped sharing: ${told.value}")
    }

    /**
     * Wren in Kit's Camp on [song], of the audio [hash], heard from [path] once [bring] did its part; then Wren listens on
     * their own and the Camp goes on to another song. [then] has the player, heard on [output] while it waits.
     */
    private suspend fun onTheirOwn(
        library: IosLibraryGraph,
        song: CardSong,
        hash: String,
        path: String,
        http: HttpPort = kits(),
        bring: suspend (made: IosHuddleGraph, host: Friend, campId: String) -> Unit = { _, _, _ -> },
        then: (IosPlayerGraph) -> Unit,
    ) {
        val host = kit.copy(level = Messages.LEVEL)
        befriend(friends = listOf(host))
        val made = launch(started = true, http = clocked(http), library = library)
        val output = OfflineOutput().also { this.output = it }
        val player = player(made, emptyList(), output)
        // Off the main thread, as Huddle's own: the Camp asks the player there.
        suspend fun said(what: String, work: suspend (at: Long) -> Unit) {
            val done = scope.async(Dispatchers.Default) { work(Clock.System.now().toEpochMilliseconds()) }
            assertTrue(mainUntil(20.seconds, each = { output.render() }) { done.isCompleted }, "no answer to $what")
            done.await()
        }
        val campId = "k".repeat(22)
        fun state(at: Long, seq: Long, song: CardSong, hash: String) = Message.CampState(
            "state-$seq", at, campId, seq, serverMs = at, positionMs = 0, playing = true, song = song, hash = hash, membersKeep = false,
            members = listOf(CampMember("Wren", CampMemberState.LISTENING, self = "s-wren")), join = CampJoin.FREE,
        )
        said("the invite") { made.camp.received(host, Message.CampSignal("invite", it, campId, CampSignalType.INVITE, song = song, startedAt = it, join = CampJoin.FREE)) }
        said("the join") { assertTrue(made.camp.join(campId), "${made.camp.view.value}") }
        said("its song") { made.camp.received(host, state(it, 1, song, hash)) }
        said("its song's file") { bring(made, host, campId) }
        assertTrue(mainUntil(30.seconds, each = { output.render() }) { player.playing.value && !player.engine.campHolding }, "not heard: ${made.camp.view.value}, ${made.files.incoming.value}")
        assertEquals(path, player.core.book.value.current?.current?.song?.path)
        assertTrue(path in made.files.arriving.value, "its tags are kept")
        assertTrue(mainUntil(each = { output.render() }) { nows.lastOrNull()?.song?.title == song.title }, "Kit is not told of the Camp's song: ${told.value}")

        said("Listen on my own") { assertTrue(made.camp.stepOut(StepOut.OWN)) }
        player.core.ownCopy()
        said("the Camp's next song") { made.camp.received(host, state(it, 2, CardSong("Copper Ferry", "Rook", null, 200_000), "h-ferry")) }
        assertEquals("h-ferry" to null, made.camp.view.value.state?.hash to made.camp.playingSong(path), "the Camp itself names it no more")
        assertEquals(path to true, player.core.book.value.current?.current?.song?.path to player.engine.playWhenReady, "it plays on")
        then(player)
    }

    /** A tone of a minute at [at]. */
    private fun minute(at: Path) = wav(at, 8_000, List(60 * 8_000) { if (it % 20 < 10) 0.2 else -0.2 })

    // Changed on purpose (council, units 4 and 5): only a song's arriving address is told by the tags kept of it; a saved one is the library's.
    @Test
    fun `Kit is told nothing of a song hidden here that a Camp played once you listen on your own and the Camp moved on`() = runBlocking {
        val saved = SongRef("kjb-docs:/Tide Line.wav")
        val library = library(settings = Settings(library = LibrarySettings(hiddenSongs = listOf(saved))))
        minute(folder / "Documents" / "Tide Line.wav")
        library.repository.refresh()
        val read = withTimeout(10.seconds) { library.repository.state.first { (it as? LibraryState.Ready)?.library?.resolver?.find(saved) != null } as LibraryState.Ready }.library
        assertNull(read.song(saved.path), "hidden")
        val tide = CardSong("Tide Line", "Rook", null, 60_000)
        val size = checkNotNull(FileSystem.SYSTEM.metadata(folder / "Documents" / "Tide Line.wav").size)
        val row = IncomingFile(FILE, kit.id, tide, SongFile("h-tide", "wav", FILE, "kjb-huddle.test", size, 1, 4_000_000_000_000), FileStage.SAVED, at = Clock.System.now().toEpochMilliseconds(), saved = saved.path)
        FileSystem.SYSTEM.createDirectories(folder / "huddle")
        FileSystem.SYSTEM.write(folder / "huddle" / "huddle-files.json") { writeUtf8("""{"incoming":[${Json.encodeToString(IncomingFile.serializer(), row)}]}""") }
        onTheirOwn(library, tide, "h-tide", saved.path) { player ->
            player.seekTo(1_000)
            assertEquals(1_000L, player.engine.positionMs)
            // Kit saw the Camp's song: it stops there, and nothing more comes of it.
            assertTrue(mainUntil { nows.last().state == NowState.STOPPED }, "Kit heard ${told.value}")
            assertFalse(mainUntil(2.seconds) { nows.last().state != NowState.STOPPED }, "Kit heard ${told.value}")
        }
    }

    @Test
    fun `Kit is told of a song only the Camp brought also once you listen on your own and the Camp moved on`() = runBlocking {
        val library = library()
        minute(folder / "lantern.wav")
        val (file, sealed) = friendsFile(FileSystem.SYSTEM.read(folder / "lantern.wav") { readByteArray() }, "wav")
        val songs = SongServer(file.size, listOf(sealed))
        val mail = kits()
        val lantern = CardSong("Paper Lantern", "Rook", null, 60_000)
        onTheirOwn(
            library, lantern, file.hash, "kjbfile://$FILE",
            http = { request -> if (request.url.endsWith("/messages/send")) mail.exchange(request) else songs.exchange(request) },
            bring = { made, host, campId ->
                val card = Message.Share("card", Clock.System.now().toEpochMilliseconds(), Card(CardKind.SONG, listOf(lantern), file = file.copy(campId = campId)))
                made.files.received(host, card)
                made.camp.received(host, card)
            },
        ) { player ->
            player.seekTo(1_000)
            assertEquals(1_000L, player.engine.positionMs)
            assertTrue(mainUntil { nows.last().positionMs == 1_000L }, "Kit heard ${told.value}")
            assertEquals("Paper Lantern" to NowState.PLAYING, nows.last().let { it.song.title to it.state })
        }
    }

    /** The songs' covers read by the app's own [SongPicture.read]: how many reads began, and how many ended. */
    private val readsBegun = MutableStateFlow(0)
    private val readsEnded = MutableStateFlow(0)

    private fun reading(of: SongPicture): CoverFound<ByteArray>? {
        readsBegun.update { it + 1 }
        return of.read().also { readsEnded.update { it + 1 } }
    }

    /** [song]'s cover as Kit gets it once it was read: with a now of its own, or else with one of the song's next ones, heartbeat [beat] and on. */
    private fun covered(song: SongRef, began: Long, beat: Int): ByteArray {
        for (next in beat until beat + 10) {
            if (nows.any { it.cover != null }) break
            val before = nows.size
            plays(1, song, began, next * SharedPlays.HEARTBEAT_MS)
            assertTrue(mainUntil(60.seconds) { nows.size > before }, "not told at heartbeat $next: $nows")
        }
        return assertNotNull(nows.firstNotNullOfOrNull { it.cover }, "no cover: $nows").jpeg
    }

    private val auks by lazy { graph(home = folder / "auk", sockets = null).huddle }

    /** Auk's Huddle asks for the cover of a song told only now: one for the last song told here would have been asked for before it. */
    private fun askedSince() {
        val asked = MutableStateFlow(false)
        auks.listening(NowState.PLAYING, 0, Clock.System.now().toEpochMilliseconds(), coverOf = {
            asked.value = true
            null
        }) { CardSong("Tide Bell", "Kit Calloway", null, 180_000) to false }
        assertTrue(mainUntil(60.seconds) { asked.value }, "Auk's is not asked for")
    }

    @Test
    fun `Kit sees the song's own cover once it kept playing`() = runBlocking {
        val tagged = fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags/kelp-lighthouse-v24-ape.mp3"
        // Drawn before Kit waits for it: the first picture a process draws can take a simulator seconds.
        val cover = jpegOf(friendsCover(assertNotNull(AvTagReader().artwork(tagged))))
        val (library, song) = lantern(FileSystem.SYSTEM.read(tagged) { readByteArray() })
        launch(http = kits(), library = library, picture = ::reading)
        val began = Clock.System.now().toEpochMilliseconds()
        plays(1, song, began, 0)
        assertTrue(mainUntil(60.seconds) { readsEnded.value == 1 }, "never read")
        assertContentEquals(cover, covered(song, began, beat = 1))
    }

    @Test
    fun `Kit sees the picture in the song's folder when the song has none of its own`() = runBlocking {
        val tagged = fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags/kelp-lighthouse-v24-ape.mp3"
        val picture = assertNotNull(AvTagReader().artwork(tagged))
        // Drawn before Kit waits for it: the first picture a process draws can take a simulator seconds.
        val cover = jpegOf(friendsCover(picture))
        FileSystem.SYSTEM.createDirectories(folder / "Documents" / "Tide")
        FileSystem.SYSTEM.write(folder / "Documents" / "Tide" / "AlbumArt.jpg") { write(picture) }
        assertEquals<CoverFound<ByteArray>?>(CoverFound.NoArt, AvTagReader().picture(fixture("first-44-mono.mp3")), "the song has none")
        val (library, song) = lantern(FileSystem.SYSTEM.read(fixture("first-44-mono.mp3")) { readByteArray() }, "Tide/Paper Lantern.mp3")
        launch(http = kits(), library = library, picture = ::reading)
        val began = Clock.System.now().toEpochMilliseconds()
        plays(1, song, began, 0)
        assertTrue(mainUntil(60.seconds) { readsEnded.value == 1 }, "never read")
        assertContentEquals(cover, covered(song, began, beat = 1))
    }

    @Test
    fun `a cover that could not be read is not taken for none and is read again after the song's next now`() = readAgain { _, _ -> Random(2).nextBytes(20_000) }

    @Test
    fun `a picture that could not be drawn is not taken for none and is read again after the song's next now`() =
        readAgain { song, picture ->
            val at = song.toByteString().indexOf(picture.toByteString())
            assertTrue(at > 0, "its picture is not in it")
            song.copyOf().apply { fill('x'.code.toByte(), at, at + picture.size) }
        }

    /** A song's cover reaches Kit from the second read of its file, which is as [first] makes it, of the song and its one picture, till the first read ended, and it is not read a third time. */
    private fun readAgain(first: (song: ByteArray, picture: ByteArray) -> ByteArray) = runBlocking {
        val tagged = fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags/salt-clock.flac"
        val whole = FileSystem.SYSTEM.read(tagged) { readByteArray() }
        // Drawn before Kit waits for it: the first picture a process draws can take a simulator seconds.
        val cover = jpegOf(friendsCover(assertNotNull(AvTagReader().artwork(tagged))))
        val (library, song) = lantern(first(whole, assertNotNull(EmbeddedLyrics.flacPicture(tagged))), "Paper Lantern.flac")
        launch(http = kits(), library = library, picture = ::reading)
        val began = Clock.System.now().toEpochMilliseconds()
        plays(1, song, began, 0)
        assertTrue(mainUntil(60.seconds) { readsEnded.value == 1 }, "never read")
        FileSystem.SYSTEM.write(folder / "Documents" / "Paper Lantern.flac") { write(whole) }
        // A read is counted as ended before its picture is drawn and Huddle has the answer: the first of these may come too early.
        for (beat in 1..2) {
            plays(1, song, began, beat * SharedPlays.HEARTBEAT_MS)
            assertTrue(mainUntil(60.seconds) { nows.size > beat }, "not told at heartbeat $beat: $nows")
        }
        assertTrue(mainUntil(60.seconds) { readsEnded.value == 2 }, "not read again")
        assertContentEquals(cover, covered(song, began, beat = 3))
        askedSince()
        assertEquals(2, readsBegun.value)
    }

    @Test
    fun `a song played from a Camp's file goes to friends without a cover as on Android and that file is never read for one`() = runBlocking {
        val (made, song) = brought(
            fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags/kelp-lighthouse-v24-ape.mp3",
            friend = kit.copy(level = Messages.LEVEL),
            http = { server ->
                val kits = kits()
                object : HttpPort {
                    override suspend fun exchange(request: HttpRequest): HttpAnswer = if (request.url.endsWith("/messages/send")) kits.exchange(request) else server.exchange(request)
                }
            },
            picture = ::reading,
        )
        assertIs<CoverFound.Own<ByteArray>>(SongPicture.of(song.path)?.read(), "the file has one")
        val library = libraries.single()
        library.repository.refresh()
        val boot = { sinceBootNanos() / 1_000_000 }
        made.camp.attach(FakePlayer(boot).apply { now = CampNow(CardSong("Paper Lantern", "Rook", null, 200_000), made.files.incoming.value.getValue(FILE).file.hash, 0, true, emptyList(), readMs = boot(), queue = emptyList()) })
        assertTrue(made.camp.start(listOf(kit.id), CampSettings()))
        val began = Clock.System.now().toEpochMilliseconds()
        for (beat in 0..1) {
            plays(1, song, began, beat * SharedPlays.HEARTBEAT_MS)
            assertTrue(mainUntil(60.seconds) { nows.size > beat }, "not told at heartbeat $beat: ${told.value}")
            askedSince()
            assertEquals(0, readsBegun.value, "read at heartbeat $beat")
        }
        assertEquals(listOf("Paper Lantern" to null, "Paper Lantern" to null), nows.map { it.song.title to it.cover })
        // Kept as the answer for the song, where null would be asked for at each heartbeat.
        assertEquals<CoverFound<ByteArray>?>(CoverFound.NoArt, made.cover(library, song.path))
        assertNull(made.cover(library, "kjb-docs:/Paper Lantern.mp3"), "a library song whose file is not there now is asked for again")
    }

    private fun jpegOf(cover: CoverFound<ByteArray>?): ByteArray = assertIs<CoverFound.Own<ByteArray>>(cover).cover

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `a cover of any shape goes to friends square from its middle and a small one as large as it is`() {
        for ((width, height) in listOf(48 to 48, 96 to 96, 97 to 97, 40 to 30, 30 to 40, 400 to 200, 200 to 96, 95 to 1_000, 1_200 to 1_200)) {
            // Blue in the middle square, red beside it.
            val shorter = minOf(width, height).toDouble()
            val made = jpegOf(friendsCover(png(width, height) {
                UIColor.redColor.setFill()
                UIRectFill(CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()))
                UIColor.blueColor.setFill()
                UIRectFill(CGRectMake((width - shorter) / 2, (height - shorter) / 2, shorter, shorter))
            }))
            val side = minOf(width, height, Messages.COVER_PX)
            val picture = checkNotNull(made.usePinned { UIImage.imageWithData(NSData.create(bytes = it.addressOf(0), length = made.size.toULong())) })
            assertEquals(side.toDouble() to side.toDouble(), picture.size.useContents { this.width to this.height }, "of $width x $height")
            val pixels = ByteArray(side * side * 4)
            pixels.usePinned {
                val context = CGBitmapContextCreate(it.addressOf(0), side.toULong(), side.toULong(), 8u, side.toULong() * 4u, CGColorSpaceCreateDeviceRGB(), CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value)
                CGContextDrawImage(context, CGRectMake(0.0, 0.0, side.toDouble(), side.toDouble()), picture.CGImage)
                CGContextRelease(context)
            }
            val middle = side / 2
            for ((x, y) in listOf(middle to middle, 2 to middle, side - 3 to middle, middle to 2, middle to side - 3)) {
                val (red, blue) = ((y * side + x) * 4).let { at -> pixels[at].toUByte().toInt() to pixels[at + 2].toUByte().toInt() }
                assertTrue(red < 60 && blue > 190, "$width x $height at $x, $y: red $red, blue $blue")
            }
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `a cover goes to friends within its most bytes or not at all and only one that could not be drawn is asked for again`() {
        val random = Random(1)
        // Grey, with more and more rows of the loudest noise: the first goes at the best quality, and some of the next are too large for it.
        val sent = (0..96 step 8).map { rows ->
            val picture = png(96, 96) {
                UIColor.grayColor.setFill()
                UIRectFill(CGRectMake(0.0, 0.0, 96.0, 96.0))
                for (x in 0 until 96) for (y in 0 until rows) {
                    val (red, green, blue) = List(3) { random.nextInt(2).toDouble() }
                    UIColor.colorWithRed(red, green, blue, 1.0).setFill()
                    UIRectFill(CGRectMake(x.toDouble(), y.toDouble(), 1.0, 1.0))
                }
            }
            (assertNotNull(friendsCover(picture), "$rows rows of noise") as? CoverFound.Own)?.cover
        }
        val sizes = sent.map { it?.size }
        assertTrue(sizes.all { it == null || it <= Messages.COVER_MAX_BYTES }, "$sizes bytes")
        val best = tables(assertNotNull(sent.first()))
        assertTrue(sent.any { it != null && tables(it) != best }, "none at a lower quality: $sizes bytes")
        // Of a claim that large ImageIO may give no size, so this one is real.
        assertEquals<CoverFound<ByteArray>?>(CoverFound.NoArt, friendsCover(greyJpeg(9_000)))
        assertNull(friendsCover(audio(100)))
    }

    /** The quantization tables of [jpeg], which its quality alone decides. */
    private fun tables(jpeg: ByteArray): List<List<Byte>> = buildList {
        fun byte(at: Int) = jpeg[at].toUByte().toInt()
        var at = 2
        while (at + 3 < jpeg.size && byte(at) == 0xFF && byte(at + 1) != 0xDA) {
            val end = at + 2 + byte(at + 2) * 256 + byte(at + 3)
            if (byte(at + 1) == 0xDB) add(jpeg.slice(at + 4 until minOf(end, jpeg.size)))
            at = end
        }
    }.also { assertTrue(it.isNotEmpty(), "no tables in ${jpeg.size} bytes") }

    /** A real JPEG of [side] x [side] in mid grey, two bits to a block, as :shared-ui's tests make it (PhotosIosTest.kt). */
    private fun greyJpeg(side: Int): ByteArray {
        fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
        val code = bytes(1) + ByteArray(16)
        val blocks = (side + 7) / 8
        return bytes(0xFF, 0xD8, 0xFF, 0xDB, 0, 67, 0) + ByteArray(64) { 1 } +
            bytes(0xFF, 0xC0, 0, 11, 8, side shr 8, side and 0xFF, side shr 8, side and 0xFF, 1, 1, 0x11, 0) +
            bytes(0xFF, 0xC4, 0, 20, 0x00) + code + bytes(0xFF, 0xC4, 0, 20, 0x10) + code +
            bytes(0xFF, 0xDA, 0, 8, 1, 1, 0, 0, 63, 0) + ByteArray((blocks * blocks + 3) / 4) + bytes(0xFF, 0xD9)
    }

    /** A picture of [width] by [height] as a PNG, with what [draw] puts in it. */
    @OptIn(ExperimentalForeignApi::class)
    private fun png(width: Int, height: Int, draw: () -> Unit): ByteArray {
        val data = UIGraphicsImageRenderer(CGSizeMake(width.toDouble(), height.toDouble()), UIGraphicsImageRendererFormat().apply { scale = 1.0 }).PNGDataWithActions { draw() }
        return checkNotNull(data.bytes).readBytes(data.length.toInt())
    }

    /** KJB in front, the real player telling Huddle as the process's does, and Kit told that it plays; its server's next answers are [answer]'s. With [files] the song goes to Kit too, three parts of it under way. */
    private suspend fun playing(answer: MutableStateFlow<HttpAnswer?>, files: SongServer? = null): IosPlayerGraph {
        val (library, song) = lantern(MINUTE, "Paper Lantern.wav")
        val graph = launch(started = true, http = kits(answer, files), library = library)
        files?.let { threeParts(graph, library, it) }
        val out = OfflineOutput().also { output = it }
        val made = player(graph, listOf(song(library)), out)
        made.core.switch(Move.START) { it.play(listOf(song), 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        assertTrue(mainUntil { made.engine.loaded.size == 1 }, "the song is not loaded")
        made.setPlayWhenReady(true)
        assertTrue(mainUntil(10.seconds) { nows.size == 1 }, "Kit heard ${told.value}")
        return made
    }

    /**
     * Dispatchers.IO busy till [held] is let go, as on a phone with much to read and write. It has one queue, first come first
     * served: what KJB gives it from here on waits behind these, whatever its threads still do.
     */
    @OptIn(ExperimentalForeignApi::class)
    private fun holdIo() {
        held.value = true
        repeat(IO_THREADS) {
            scope.launch(Dispatchers.IO) {
                holding.update { it + 1 }
                while (held.value) usleep(1_000u)
            }
        }
        // Ahead of KJB's work: while this one waits, so does that. Looked at in [close].
        scope.launch(Dispatchers.IO) { if (held.value) threadLeft.value = true }
    }

    @Test
    fun `a pause in the background reaches Kit before iOS's time is given back however late the other threads are`() = runBlocking {
        val answer = MutableStateFlow<HttpAnswer?>(SENT)
        val player = playing(answer)
        post(UIApplicationDidEnterBackgroundNotification)
        assertEquals(emptyList(), tasks, "asked for while it plays")
        answer.value = null
        holdIo()
        player.setPlayWhenReady(false)
        // Looked at before the main queue's next turn, as the sound ends with the pause.
        assertTrue(mainUntil { !IosHuddleGraph.sounding.value }, "it still sounds")
        assertEquals(listOf("asked"), tasks, "as its sound ended")
        assertTrue(mainUntil { PLAYER_DONE in calls.value }, "the player keeps its own time")
        held.value = false
        assertFalse(mainUntil(1.seconds) { tasks.size > 1 }, "given back before Kit was told")
        answer.value = SENT
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "$tasks")
        assertEquals(listOf(NowState.PLAYING, NowState.PAUSED), nows.map { it.state })
    }

    @Test
    fun `a pause just before KJB leaves the front has iOS's time once its last sound is out however late the other threads are`() = runBlocking {
        val answer = MutableStateFlow<HttpAnswer?>(SENT)
        val player = playing(answer)
        holdIo()
        player.setPlayWhenReady(false)
        post(UIApplicationDidEnterBackgroundNotification)
        // Its last sound keeps KJB running till then.
        assertTrue(mainUntil { !IosHuddleGraph.sounding.value }, "its last sound is not out")
        assertEquals(listOf("asked"), tasks)
        held.value = false
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "$tasks")
        assertEquals(listOf(NowState.PLAYING, NowState.PAUSED), nows.map { it.state })
    }

    /** KJB behind the front, playing as Kit knows, the player's part told by hand: its song and when it began. */
    private suspend fun playingBehind(answer: MutableStateFlow<HttpAnswer?>): Pair<SongRef, Long> {
        val (library, song) = lantern()
        val made = launch(started = true, http = kits(answer), library = library)
        val began = Clock.System.now().toEpochMilliseconds()
        IosHuddleGraph.sounding.value = true
        plays(1, song, began, 0)
        assertTrue(mainUntil { nows.size == 1 }, "Kit heard ${told.value}")
        post(UIApplicationDidEnterBackgroundNotification)
        // The live link dials again up to a second after it failed: one let go meanwhile is under way too, and has iOS's time.
        assertTrue(mainUntil { made.socket?.held?.value == false && made.link.value == null && made.underWay.value == 0 }, "the live link is not let go")
        return song to began
    }

    @Test
    fun `a pause told before its last sound is out has iOS's time once it is out`() = runBlocking {
        val answer = MutableStateFlow<HttpAnswer?>(SENT)
        val (song, began) = playingBehind(answer)
        answer.value = null
        holdIo()
        plays(1, song, began, 4_000, playing = false)
        assertEquals(emptyList(), tasks, "asked for while it sounds")
        IosHuddleGraph.sounding.value = false
        assertEquals(listOf("asked"), tasks)
        held.value = false
        answer.value = SENT
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "$tasks")
        assertEquals(listOf(NowState.PLAYING, NowState.PAUSED), nows.map { it.state })
    }

    @Test
    fun `a pause told once its last sound is out has iOS's time at once`() = runBlocking {
        val answer = MutableStateFlow<HttpAnswer?>(SENT)
        val (song, began) = playingBehind(answer)
        answer.value = null
        holdIo()
        IosHuddleGraph.sounding.value = false
        assertEquals(emptyList(), tasks, "asked for with nothing to finish")
        plays(1, song, began, 4_000, playing = false)
        assertEquals(listOf("asked"), tasks)
        held.value = false
        answer.value = SENT
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "$tasks")
        assertEquals(listOf(NowState.PLAYING, NowState.PAUSED), nows.map { it.state })
    }

    @Test
    fun `a part begun and ended before the watch looked gives iOS's time back as KJB leaves the front`() = runBlocking {
        // No friends, so no live link whose own close is under way too.
        val made = launch(started = true)
        // Held as by a Camp: the link let go looks at what is under way too, and would give the time back for the watch.
        made.huddle.syncWhileInFront()
        assertTrue(mainUntil { made.front.value && made.socket?.held?.value == true && made.underWay.subscriptionCount.value > 0 }, "nothing watches yet")
        mainTurn()
        holdIo()
        try {
            // With a thread left the watch would see the part, and this test show nothing.
            withTimeoutOrNull(20.seconds) { holding.first { it == IO_THREADS } }
            assertEquals(IO_THREADS, holding.value, "threads of Dispatchers.IO held")
            made.underWay.value = 1
            post(UIApplicationDidEnterBackgroundNotification)
            assertEquals(listOf("asked"), tasks)
            made.underWay.value = 0
        } finally {
            held.value = false
        }
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "the watch saw no part, so iOS's time is kept: $tasks")
    }

    @Test
    fun `iOS's time is given back once Kit's mailbox refuses a pause in the background and with no network after its limit`() = runBlocking {
        val answer = MutableStateFlow<HttpAnswer?>(SENT)
        val player = playing(answer)
        post(UIApplicationDidEnterBackgroundNotification)
        answer.value = HttpAnswer.Answered(409, emptyMap(), """{"error":"mailbox_full"}""".encodeToByteArray())
        player.setPlayWhenReady(false)
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "refused: $tasks")

        answer.value = SENT
        player.setPlayWhenReady(true)
        assertTrue(mainUntil(10.seconds) { nows.size == 2 }, "Kit heard ${told.value}")
        answer.value = HttpAnswer.Unsent
        player.setPlayWhenReady(false)
        assertTrue(mainUntil { tasks.size == 3 }, "$tasks")
        // Tried 0.5, 2.5, 7.5 and 22.5 s after the pause.
        assertFalse(mainUntil(20.seconds) { tasks.size > 3 }, "given up too soon")
        assertTrue(mainUntil(10.seconds) { tasks.size == 4 }, "kept with no network: $tasks")
    }

    @Test
    fun `the history writes into plays db in Application Support`() = runBlocking {
        assertTrue(IosHuddleGraph.kjbFolder().toString().endsWith("/Library/Application Support/KJB"), IosHuddleGraph.kjbFolder().toString())
        val card = Sent("m1", "f1", 4_000, Card(CardKind.SONG, listOf(CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)), note = "for the drive"))

        assertTrue(graph().history.keep(listOf(card), emptyList(), 0))
        assertEquals(listOf<KeptCard>(card), SqlHuddleLog(DriverSql(BundledSQLiteDriver(), (folder / "plays.db").toString())).cards(0, 10))
    }

    @Test
    fun `the process's graph closes plays db before it is let go`() = runBlocking {
        // U2h-a council r2: a test's next graph over the same folder never opens plays.db beside the old connection.
        val card = Sent("m1", "f1", 4_000, Card(CardKind.SONG, listOf(CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000))))
        val wal = folder / "plays.db-wal"
        assertTrue(launch().history.keep(listOf(card), emptyList(), 0))
        assertTrue(FileSystem.SYSTEM.exists(wal), "open, plays.db has its WAL")

        IosHuddleGraph.close()

        assertFalse(FileSystem.SYSTEM.exists(wal), "closed, SQLite took the WAL back into plays.db")
        assertNull(IosHuddleGraph.made)
    }

    @Test
    fun `KJB's launch asks Info plist's host with Info plist's version`() = serve({
        routing {
            route("/api/v1/clock") {
                handle {
                    asked += "${call.request.uri} ${call.request.headers[HttpHeaders.UserAgent]}"
                    call.respondText("""{"now":1800000000000.5}""")
                }
            }
        }
    }) { port ->
        assertEquals(1_800_000_000_000.5, launch(http = local(port)).huddle.serverClock()?.serverMs)
        assertEquals(listOf("/api/v1/clock KJB/4.6.0 ( https://github.com/Mostafa-DE/KJB )"), asked)
    }

    @Test
    fun `a debug build launched for the UI tests asks nothing over a new empty folder and a release build ignores it`() = runBlocking {
        // U2h-a council r1 A: LaunchTest runs the real app on every CI push, so no request may reach Huddle's server.
        val before = graph()
        assertTrue(before.huddle.setName("Rook"))
        before.close()
        val arguments = { listOf("KJB", IosHuddleGraph.OFFLINE) }
        val tested = IosHuddleGraph.graph({ folder }, plist::get, { offline }, { folder / "Documents" }, { library() }, { flowOf(Settings()) }, { flowOf(emptyList()) }, arguments, debug = true) { false }
        assertTrue(tested.folder != folder && tested.folder.toString().startsWith(FileSystem.SYSTEM_TEMPORARY_DIRECTORY.toString()), tested.folder.toString())
        assertEquals(IosHuddleGraph.launchFolder(arguments(), debug = true), tested.folder, "the settings' folder too")
        assertNull(tested.huddle.state.first().name, "a new empty folder: no name from a launch before")
        assertNull(tested.socket)
        assertNull(tested.huddle.serverClock())
        assertEquals(emptyList(), asked, "nothing reached the graph's network")
        IosHuddleGraph.close()
        FileSystem.SYSTEM.deleteRecursively(tested.folder)

        val release = IosHuddleGraph.graph({ folder }, plist::get, { offline }, { folder / "Documents" }, { library() }, { flowOf(Settings()) }, { flowOf(emptyList()) }, arguments, debug = false) { false }
        assertEquals(folder, release.folder)
        assertEquals("Rook", release.huddle.state.first().name)
        assertNotNull(release.socket)
        assertNull(release.huddle.serverClock())
        assertEquals(listOf("https://kjb-huddle.test/api/v1/clock"), asked)
    }

    @Test
    fun `a launch over a folder of its own has its songs in there and one without KJB's Info plist opens none`() = runBlocking {
        IosSettings.close()
        IosSettings.store { folder / "KJB" }
        IosBooks.close()
        IosBooks.store { folder / "KJB" }
        try {
            assertFailsWith<IllegalStateException> { IosHuddleGraph.graph({ folder }, { null }, { offline }) { false } }
            assertFalse(FileSystem.SYSTEM.exists(folder / "Documents"))

            FileSystem.SYSTEM.createDirectories(folder / "Documents")
            FileSystem.SYSTEM.write(folder / "Documents" / "Tide Bell.mp3") { write(audio(20_000)) }
            IosHuddleGraph.graph({ folder }, plist::get, { offline }) { false }
            // The process's library, made by then: the folder given here is not read.
            val library = IosLibraryGraph.graph { folder / "another" }
            // Its books are read on the main queue, so it runs meanwhile.
            assertTrue(mainUntil(10.seconds) { library.repository.state.value is LibraryState.Ready }, "not read")
            assertEquals("Tide Bell", song(library).title)
        } finally {
            IosLibraryGraph.close()
            val books = checkNotNull(IosBooks.close())
            assertTrue(mainUntil { books.isCompleted }, "books not closed")
            IosSettings.close()
        }
    }

    @Test
    fun `a UI test's launches share the folder it names and any other launch keeps KJB's`() {
        // U1g: LaunchTest's second launch reads the settings its first one kept; its next run starts clean.
        val named = listOf("KJB", IosHuddleGraph.OFFLINE, "launch-1")
        assertEquals(FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-offline-launch-1", IosHuddleGraph.launchFolder(named, debug = true))
        assertEquals(IosHuddleGraph.kjbFolder(), IosHuddleGraph.launchFolder(named, debug = false))
        assertEquals(IosHuddleGraph.kjbFolder(), IosHuddleGraph.launchFolder(listOf("KJB"), debug = true))
        // A name that could leave the temporary folder is not taken: the process's own one instead.
        val unnamed = IosHuddleGraph.launchFolder(listOf("KJB", IosHuddleGraph.OFFLINE), debug = true)
        assertEquals(unnamed, IosHuddleGraph.launchFolder(listOf("KJB", IosHuddleGraph.OFFLINE, "../KJB"), debug = true))
        assertEquals(FileSystem.SYSTEM_TEMPORARY_DIRECTORY, unnamed.parent)
    }

    @Test
    fun `a friend's Camp reaches this phone's Camp through Huddle and its now names it and the history keeps it once it ended`() = serve(standInHuddle()) { port ->
        val auk = graph(http = clocked(local(port)), sockets = null)
        val wren = graph(http = local(port), home = folder / "wren", sockets = null)
        assertTrue(auk.huddle.setName("Auk"))
        assertTrue(wren.huddle.setName("Wren"))
        val link = (auk.huddle.invite(null) as Invited.Link).text
        val joined = wren.huddle.accept(checkNotNull(wren.huddle.parse(link))) as Accepted.Joined
        assertTrue(auk.huddle.sync())
        val self = checkNotNull(auk.huddle.state.first().self)
        val tide = CardSong("Tide Line", "Kit Calloway", "Harbour Glass", 201_000)
        val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"
        suspend fun fromWren(make: (id: String, at: Long) -> Message) {
            assertEquals(PostAnswer.POSTED, wren.huddle.post(joined.friend.id, make = make))
            assertTrue(auk.huddle.sync())
        }

        fromWren { id, at -> Message.CampSignal(id, at, campId, CampSignalType.INVITE, song = tide, startedAt = at, join = CampJoin.FREE) }
        assertEquals(listOf(campId), auk.camp.view.value.invites.map { it.campId })
        assertTrue(auk.camp.join(campId))
        var state: Message.CampState? = null
        fromWren { id, at ->
            Message.CampState(id, at, campId, seq = 1, serverMs = at, positionMs = 0, playing = true, song = tide, hash = "h-tide", members = listOf(CampMember("Auk", CampMemberState.LISTENING, self = self)), join = CampJoin.FREE).also { state = it }
        }
        assertNotNull(withTimeoutOrNull(20_000) { auk.camp.view.first { it.phase == CampPhase.LISTENING } }, "${auk.camp.view.value}")

        auk.huddle.listening(NowState.PLAYING, 0, Clock.System.now().toEpochMilliseconds()) { tide to false }
        assertNotNull(
            withTimeoutOrNull(20_000) {
                while (wren.huddle.state.first().live[joined.friend.id]?.openCamp != campId) {
                    wren.huddle.sync()
                    delay(200)
                }
            },
            "Wren sees which Camp Auk is in: ${wren.huddle.state.first().live}",
        )

        fromWren { id, at -> checkNotNull(state).copy(id = id, at = at, seq = 2, ended = true) }
        assertNotNull(
            withTimeoutOrNull(20_000) {
                while (auk.history.recapOf(campId)?.endedAt == null) delay(200)
            },
            "the Camp in the history: ${auk.history.recapOf(campId)}",
        )
        assertEquals(listOf(tide), auk.history.recapOf(campId)?.songs?.map { it.song })
    }

    @Test
    fun `an unreadable plays db at launch is kept aside and Huddle starts`() = runBlocking {
        val junk = ByteArray(8_192) { (it * 31 + 7).toByte() }
        FileSystem.SYSTEM.createDirectories(folder)
        FileSystem.SYSTEM.write(folder / "plays.db") { write(junk) }
        val made = launch()

        assertEquals(emptyList(), made.history.cards(0, 10))
        assertTrue(made.huddle.setName("Auk"))
        val names = FileSystem.SYSTEM.list(folder).map { it.name }.filter { it.startsWith("plays") && !it.endsWith("-wal") && !it.endsWith("-shm") }.sorted()
        assertEquals(listOf("plays.db", "plays.db-started-over"), names.drop(1), "$names")
        assertTrue(names.first().matches(Regex("""plays-unreadable-\d+\.db""")), "$names")
        assertContentEquals(junk, FileSystem.SYSTEM.read(folder / names.first()) { readByteArray() })
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `a plays db locked at launch is left as it is while a Camp goes on and a later play and its recap reach it without a restart`() = runBlocking {
        val before = FriendPlay("f-kit", 1_000, CardSong("Paper Lantern", "Rook", null, 200_000))
        val first = graph()
        assertTrue(first.history.keep(plays = listOf(before), playsFrom = 0))
        first.close()
        val file = (folder / "plays.db").toString()
        val names = { FileSystem.SYSTEM.list(folder).map { it.name }.filter { it.startsWith("plays") } }
        assertEquals(listOf("plays.db"), names())

        chmod(file, 0u)
        val made = camped { graph(http = SongServer(1)) }
        assertNull(made.history.plays(null, 0, 10), "locked")
        assertTrue(made.huddle.setName("Auk"))
        assertEquals(listOf("plays.db"), names())

        chmod(file, 0x180u) // 0600
        val campId = checkNotNull(made.camp.view.value.campId)
        made.camp.end()
        assertNotNull(
            withTimeoutOrNull(20_000) {
                while (made.history.recapOf(campId)?.endedAt == null) delay(200)
            },
            "the Camp in the history: ${made.history.recapOf(campId)}",
        )
        val after = FriendPlay("f-auk", 2_000, CardSong("Brass Bell", "Kit Calloway", null, 187_500))
        assertTrue(made.history.keep(plays = listOf(after), playsFrom = 0))
        assertEquals(listOf(after, before), made.history.plays(null, 0, 10))
        assertEquals(setOf("plays.db", "plays.db-shm", "plays.db-wal"), names().toSet(), "nothing put aside")
    }

    private companion object {
        /** A song file's id, as long as the server's: a card with another is one with no file. */
        const val FILE = "song-file-paperlantern"

        /** The player gave its own background time back. */
        const val PLAYER_DONE = "the player's given back"

        /** As many as Dispatchers.IO runs at once (coroutines 1.11.0, nativeMain/Dispatchers.kt). */
        const val IO_THREADS = 64

        val SENT = HttpAnswer.Answered(201, emptyMap(), "{}".encodeToByteArray())

        /** A song of a minute, made once: [mainUntil] plays a bit over half of what it waits, so no test's waits reach its end. */
        val MINUTE: ByteArray by lazy {
            val tones = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-minute-${Random.nextLong().toULong()}"
            FileSystem.SYSTEM.read(longSong(tones, "long-48000-0.wav", seconds = 60.0)) { readByteArray() }.also { FileSystem.SYSTEM.deleteRecursively(tones) }
        }

        /** An upload's end in the background, its parts aside. */
        val ENDED = listOf("asked", "files/done", "messages/send", "given back")

        /** The size of a song of five parts, the last of them short. */
        const val FIVE_PARTS = 4 * FileSeal.PART_RECORDS * FileSeal.RECORD_BYTES + 10

        const val LATE = 4_000
    }
}
