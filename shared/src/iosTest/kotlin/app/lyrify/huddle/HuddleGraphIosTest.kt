package app.lyrify.huddle

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.lyrify.SecureRandom
import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.IosBooks
import app.lyrify.library.AvTagReader
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongResolver
import app.lyrify.library.TagsRead
import app.lyrify.player.AvNodeGraph
import app.lyrify.player.IosPlayerGraph
import app.lyrify.player.Move
import app.lyrify.player.OfflineOutput
import app.lyrify.player.Phone
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.fixture
import app.lyrify.player.longSong
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import app.lyrify.stats.DriverSql
import app.lyrify.stats.PlayEvent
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSRunLoop
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.create
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.Network.nw_path_t
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIColor
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIRectFill
import platform.posix.chmod
import platform.posix.usleep
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
 * the app's state as seams), where its files go, the push entry and its one writer, the front rule, the host it asks,
 * an unreadable plays.db at launch (I2c-a's rule, end to end), its idle Camp (U2h-a), and friends' song files (I2d) with a
 * [SongServer]. On CI only, on the simulator.
 */
@OptIn(ExperimentalCoroutinesApi::class)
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

    /** Dispatchers.IO had a thread left while [held]. */
    private val threadLeft = MutableStateFlow(false)

    /** The player's phone: no other sound, and its own background time given back told in [calls]. */
    private inner class PlayersPhone : Phone {
        override val output = OutputKey(OutputKind.WIRED)
        override val taskLeftMs = 30_000L
        override val othersSound = false

        override fun activate(): Boolean = true

        override fun deactivate() = Unit

        override fun beginTask() = Unit

        override fun endTask() = calls.update { it + PLAYER_DONE }
    }

    /** iOS ending the time it gave last. */
    private var expire: () -> Unit = {}

    private fun library(home: Path = folder): IosLibraryGraph {
        FileSystem.SYSTEM.createDirectories(home / "Documents")
        return IosLibraryGraph(home / "Documents", { _, song, _ -> TagsRead.Read(song) }, flowOf(Settings())).also { libraries += it }
    }

    private fun graph(host: String = "kjb-huddle.test", http: HttpPort = offline, retryMs: Long = 60_000, home: Path = folder, library: IosLibraryGraph = library(home), unlocked: UnlockedFiles = UnlockedFiles()) =
        IosHuddleGraph(home, home / "Documents", library, flowOf(Settings()), flowOf(emptyList()), host, "kjb.test", "4.6.0", http, retryMs = retryMs, unlocked = unlocked).also { graphs += it }

    /** The process's graph as KJB's launch makes it, over [folder], with [info] as Info.plist and KJB [started] or not. */
    private fun launch(info: Map<String, String> = plist, started: Boolean = false, http: HttpPort = offline, library: IosLibraryGraph = library(), paths: (heard: (nw_path_t) -> Unit) -> () -> Unit = { {} }) = IosHuddleGraph.graph(
        { folder }, info::get, { http }, { folder / "Documents" }, { library }, { flowOf(Settings()) }, { flowOf(favourites) },
        awake = { expired ->
            calls.update { it + "asked" }
            expire = expired
            { calls.update { it + "given back" } }
        },
        paths = paths,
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

    private val key = ByteArray(32) { 7 }

    /** A friend on KJB 4.2: a song sent to them goes up at once. */
    private val kit = Friend("f-kit", "Kit", "out-kit", "in-kit", HuddleCrypto.encode(key), HuddleCrypto.encode(key), "join-kit", addedAt = 1, level = Messages.FILE_LEVEL)

    /** Huddle in [home] with Kit as its friend. */
    private fun befriend(home: Path = folder) {
        FileSystem.SYSTEM.createDirectories(home / "huddle")
        FileSystem.SYSTEM.write(home / "huddle" / "huddle.json") { writeUtf8(HuddleJson.encode(HuddleState(name = "Wren", self = "s-wren", level = Messages.LEVEL, friends = listOf(kit)))) }
    }

    /** [size] bytes, never 0xFF, so no MPEG frame: their hash is by the bytes. */
    private fun audio(size: Int) = ByteArray(size) { (it % 251).toByte() }

    /** The one song in [library], once it is read. */
    private suspend fun song(library: IosLibraryGraph): Song = withTimeout(10.seconds) { library.repository.state.first { (it as? LibraryState.Ready)?.library?.songs?.size == 1 } as LibraryState.Ready }.library.songs.single()

    /**
     * Huddle's server and its bucket for one song file of [size] bytes: each part PUT waits till [let] has let it through,
     * and [sealed] is what a download gives. [inbox] is handed out to the first read.
     */
    private inner class SongServer(private val size: Long, private val sealed: List<ByteArray> = emptyList(), private var inbox: String? = null, let: Int = Int.MAX_VALUE) : HttpPort {
        private val parts = (FileSeal.records(size) + FileSeal.PART_RECORDS - 1) / FileSeal.PART_RECORDS
        val let = MutableStateFlow(let)

        /** Parts whose PUT began, or GETs of the friend's; and the bodies that went up, by part. */
        val begun = MutableStateFlow(0)
        val up = MutableStateFlow<Map<Int, ByteArray>>(emptyMap())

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
                name == "files/create" -> answer(201, """{"file":"$FILE","parts":$parts,"expiresAt":4000000000000,"urls":[$links]}""")
                name == "files/download" -> answer(200, """{"size":$size,"parts":$parts,"expiresAt":4000000000000,"complete":${there.value},"urls":[$links]}""")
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
    private fun mainUntil(within: Duration = 5.seconds, done: () -> Boolean): Boolean {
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
        assertEquals(emptyList(), withTimeoutOrNull(5_000) { shown.first { it != null } }?.friends)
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

    @Test
    fun `a push token is kept and a null token clears it`() = runBlocking<Unit> {
        val made = launch()

        pushToken("token-wren")
        assertEquals("token-wren", withTimeoutOrNull(5_000) { made.huddle.state.first { it.push != null } }?.push)
        pushToken(null)
        assertNotNull(withTimeoutOrNull(5_000) { made.huddle.state.first { it.push == null } }, "cleared")
    }

    @Test
    fun `a launch writes no push token so the one kept from the last run stays until Firebase gives one`() = runBlocking {
        val before = graph()
        assertTrue(before.huddle.setPush("token-old"))
        before.close()
        val made = launch()

        delay(1_000)
        assertEquals("token-old", made.huddle.state.first().push)
    }

    @Test
    fun `a null token as Firebase's first clears the one kept from the last run`() = runBlocking<Unit> {
        val before = graph()
        assertTrue(before.huddle.setPush("token-old"))
        before.close()
        val made = launch()

        pushToken(null)
        assertNotNull(withTimeoutOrNull(5_000) { made.huddle.state.first { it.push == null } }, "cleared")
    }

    @Test
    fun `a newer token that comes as a failed write's wait ends is the one written`() = runTest {
        val tokens = Channel<String?>(Channel.CONFLATED)
        val writes = mutableListOf<String?>()
        // Its wait is set before the writer's, so at 100 ms the newer token comes first and the wait's end right after.
        launch {
            delay(100)
            tokens.trySend("token-c")
        }
        backgroundScope.launch {
            IosHuddleGraph.writeTokens(tokens, 100, {}) { token ->
                writes += token
                writes.size > 1
            }
        }
        tokens.trySend("token-a")
        advanceTimeBy(101)
        runCurrent()

        assertEquals<List<String?>>(listOf("token-a", "token-c"), writes)
    }

    @Test
    fun `a token whose write throws is logged and the writer takes the next`() = runTest {
        val tokens = Channel<String?>(Channel.CONFLATED)
        val writes = mutableListOf<String?>()
        val lines = mutableListOf<String>()
        backgroundScope.launch {
            // The writer ending is what the test is for, so its throw is kept out of the test's own failure.
            runCatching {
                IosHuddleGraph.writeTokens(tokens, 100, lines::add) { token ->
                    writes += token
                    check(token != "token-a") { "not a file error" }
                    true
                }
            }
        }
        tokens.trySend("token-a")
        runCurrent()
        tokens.trySend("token-c")
        runCurrent()

        assertEquals<List<String?>>(listOf("token-a", "token-c"), writes)
        assertEquals(listOf("huddle push: wake-up address not written (IllegalStateException)"), lines)
    }

    @Test
    fun `a push token huddle json could not keep is written again later`() = runBlocking {
        val made = graph(retryMs = 200)
        val keys = (folder / "huddle").toString()
        // Read and list only, so huddle.json cannot be written.
        chmod(keys, 320u)
        try {
            made.tokens.trySend("token-kit")
            // Past huddle.json's own three tries, 100, 200 and 400 ms apart.
            delay(3_000)
            assertNull(made.huddle.state.first().push)
        } finally {
            chmod(keys, 493u)
        }

        assertEquals("token-kit", withTimeoutOrNull(10_000) { made.huddle.state.first { it.push != null } }?.push)
    }

    @Test
    fun `a newer token that comes while a failed one waits is the one kept`() = runBlocking {
        val made = graph(retryMs = 200)
        val keys = (folder / "huddle").toString()
        chmod(keys, 320u)
        try {
            made.tokens.trySend("token-a")
            // Three failed writes of token-a: it waits 800 ms for its fourth.
            delay(3_000)
        } finally {
            chmod(keys, 493u)
        }
        made.tokens.trySend("token-c")

        assertEquals("token-c", withTimeoutOrNull(5_000) { made.huddle.state.first { it.push == "token-c" } }?.push)
        // Past that wait, so a write of token-a still waiting would have come.
        delay(2_000)
        assertEquals("token-c", made.huddle.state.first().push)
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

    /** A server with [bytes] as Rook's song [title], its card in the first read's inbox. */
    private fun friendsSong(bytes: ByteArray, title: String = "Paper Lantern"): SongServer {
        val size = bytes.size.toLong()
        val fileKey = ByteArray(32) { 9 }
        val sealed = sealPart({ offset, into -> bytes.copyInto(into, 0, offset.toInt(), offset.toInt() + into.size) }, fileKey, size, 0).second
        val file = SongFile("bytes:$size:${bytes.toByteString().sha256().hex()}", "mp3", FILE, "kjb-huddle.test", size, 1, 4_000_000_000_000, HuddleCrypto.encode(fileKey), HuddleCrypto.encode(ByteArray(32) { 5 }))
        val card = Message.Share("m1", 1_800_000_000_000, Card(CardKind.SONG, listOf(CardSong(title, "Rook", null, 200_000)), file = file))
        val data = HuddleCrypto.encode(HuddleCrypto.seal(key, Messages.encode(card), "in-kit".encodeToByteArray(), SecureRandom()))
        return SongServer(size, listOf(sealed), """{"now":1800000000000,"mailboxes":[{"mailbox":"in-kit","messages":[{"id":"1","sentAt":1800000000000,"data":"$data"}]}]}""")
    }

    @Test
    fun `each file of song files is made to be read while the phone is locked`() = runBlocking {
        befriend()
        val marked = MutableStateFlow<Set<String>>(emptySet())
        val library = library()
        val made = graph(http = friendsSong(audio(300_000)), library = library, unlocked = UnlockedFiles { file -> marked.update { it + file.name } })
        made.network.value = FileNetwork.WIFI
        made.front.value = true
        made.huddle.sync()

        assertTrue(mainUntil(20.seconds) { made.files.incoming.value[FILE]?.stage == FileStage.SAVED }, "${made.files.incoming.value}")
        assertEquals(setOf("huddle-files.json.new", "$FILE.mp3", "$FILE.mp3.got", ".Rook - Paper Lantern.mp3.part"), marked.value)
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
    private suspend fun sending(server: SongServer): IosHuddleGraph {
        befriend()
        val library = library()
        FileSystem.SYSTEM.write(folder / "Documents" / "Paper Lantern.mp3") { write(audio(FIVE_PARTS)) }
        library.repository.refresh()
        val made = launch(started = true, http = server, library = library)
        assertTrue(mainUntil { made.front.value })
        made.network.value = FileNetwork.WIFI
        assertEquals(SendAnswer.SENT, made.files.send(song(library), listOf("f-kit"), note = null))
        assertTrue(mainUntil(20.seconds) { server.begun.value == 3 }, "three at a time")
        return made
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

    /** What Kit's KJB got, in order. */
    private val told = MutableStateFlow<List<Message>>(emptyList())
    private val nows: List<Message.Now> get() = told.value.filterIsInstance<Message.Now>()

    /** Huddle's server for what Kit is told: each message waits while [answer] is null. */
    private fun kits(answer: StateFlow<HttpAnswer?> = MutableStateFlow(SENT)) = object : HttpPort {
        override suspend fun exchange(request: HttpRequest): HttpAnswer {
            if (!request.url.endsWith("/messages/send")) return HttpAnswer.Unsent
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
    private suspend fun lantern(file: ByteArray = audio(100), name: String = "Paper Lantern.mp3"): Pair<IosLibraryGraph, SongRef> {
        befriend()
        val library = library()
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

    @Test
    fun `Kit sees the song's own cover once it kept playing`() = runBlocking {
        val tagged = fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags/kelp-lighthouse-v24-ape.mp3"
        val (library, song) = lantern(FileSystem.SYSTEM.read(tagged) { readByteArray() })
        launch(http = kits(), library = library)
        val began = Clock.System.now().toEpochMilliseconds()
        plays(1, song, began, 0)
        // One read later than COVER_WAIT_MS goes with the song's next now, a minute on.
        if (!mainUntil(8.seconds) { nows.any { it.cover != null } }) plays(1, song, began, SharedPlays.HEARTBEAT_MS)
        assertTrue(mainUntil(10.seconds) { nows.any { it.cover != null } }, "no cover: $nows")
        assertContentEquals(friendsCover(assertNotNull(AvTagReader().artwork(tagged))), nows.firstNotNullOf { it.cover }.jpeg)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun `a cover goes to friends square from its middle and small and what is no picture does not`() {
        val format = UIGraphicsImageRendererFormat().apply { scale = 1.0 }
        // 400 by 200: blue in the middle 200, red beside it.
        val wide = UIGraphicsImageRenderer(CGSizeMake(400.0, 200.0), format).PNGDataWithActions {
            UIColor.redColor.setFill()
            UIRectFill(CGRectMake(0.0, 0.0, 400.0, 200.0))
            UIColor.blueColor.setFill()
            UIRectFill(CGRectMake(100.0, 0.0, 200.0, 200.0))
        }
        val made = assertNotNull(friendsCover(checkNotNull(wide.bytes).readBytes(wide.length.toInt())), "no cover made")
        assertTrue(made.size <= Messages.COVER_MAX_BYTES, "${made.size} bytes")
        val picture = checkNotNull(made.usePinned { UIImage.imageWithData(NSData.create(bytes = it.addressOf(0), length = made.size.toULong())) })
        assertEquals(96.0 to 96.0, picture.size.useContents { width to height })
        val pixels = ByteArray(96 * 96 * 4)
        pixels.usePinned {
            val context = CGBitmapContextCreate(it.addressOf(0), 96u, 96u, 8u, 384u, CGColorSpaceCreateDeviceRGB(), CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value)
            CGContextDrawImage(context, CGRectMake(0.0, 0.0, 96.0, 96.0), picture.CGImage)
            CGContextRelease(context)
        }
        for (x in listOf(2, 48, 93)) {
            val (red, blue) = ((48 * 96 + x) * 4).let { at -> pixels[at].toUByte().toInt() to pixels[at + 2].toUByte().toInt() }
            assertTrue(red < 60 && blue > 190, "at $x: red $red, blue $blue")
        }
        assertNull(friendsCover(audio(100)))
    }

    /** KJB in front, the real player telling Huddle as the process's does, and Kit told that it plays; its server's next answers are [answer]'s. */
    private suspend fun playing(answer: MutableStateFlow<HttpAnswer?>): IosPlayerGraph {
        val (library, song) = lantern(FileSystem.SYSTEM.read(longSong(folder / "tones", "long-48000-0.wav")) { readByteArray() }, "Paper Lantern.wav")
        launch(started = true, http = kits(answer), library = library)
        val out = OfflineOutput().also { output = it }
        val books = object : BookStorage {
            override suspend fun load() = BookState()

            override suspend fun save(state: BookState) = true
        }
        val made = IosPlayerGraph(
            library.repository.state,
            library.source::fileOf,
            BookStore(books, scope),
            flowOf(Settings()),
            folder,
            newNodes = { AvNodeGraph({ library.source.fileOf(SongRef(it)) }, out.engine, out::render1) },
            newPhone = { PlayersPhone() },
        ).also { player = it }
        assertTrue(mainUntil { made.core.ready.value }, "the queues are not read")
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
        repeat(IO_THREADS) { scope.launch(Dispatchers.IO) { while (held.value) usleep(1_000u) } }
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
    fun `a pause just before KJB leaves the front has iOS's time as it leaves however late the other threads are`() = runBlocking {
        val answer = MutableStateFlow<HttpAnswer?>(SENT)
        val player = playing(answer)
        holdIo()
        player.setPlayWhenReady(false)
        post(UIApplicationDidEnterBackgroundNotification)
        // On this queue, before the post returns: iOS may stop KJB soon after.
        assertEquals(listOf("asked"), tasks)
        held.value = false
        assertTrue(mainUntil { tasks == listOf("asked", "given back") }, "$tasks")
        assertEquals(listOf(NowState.PLAYING, NowState.PAUSED), nows.map { it.state })
    }

    /** KJB behind the front, playing as Kit knows, the player's part told by hand: its song and when it began. */
    private suspend fun playingBehind(answer: MutableStateFlow<HttpAnswer?>): Pair<SongRef, Long> {
        val (library, song) = lantern()
        launch(started = true, http = kits(answer), library = library)
        val began = Clock.System.now().toEpochMilliseconds()
        IosHuddleGraph.sounding.value = true
        plays(1, song, began, 0)
        assertTrue(mainUntil { nows.size == 1 }, "Kit heard ${told.value}")
        post(UIApplicationDidEnterBackgroundNotification)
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
                    call.respondText("""{"now":1800000000000}""")
                }
            }
        }
    }) { port ->
        assertEquals(1.8e12, launch(http = local(port)).huddle.serverClock()?.serverMs)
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
    fun `the Camp is never plugged in so a friend's Camp invite reaches Huddle and leaves the Camp idle`() = serve(standInHuddle()) { port ->
        val auk = graph(http = local(port))
        val wren = graph(http = local(port), home = folder / "wren")
        assertTrue(auk.huddle.setName("Auk"))
        assertTrue(wren.huddle.setName("Wren"))
        val link = (auk.huddle.invite(null) as Invited.Link).text
        val joined = wren.huddle.accept(checkNotNull(wren.huddle.parse(link))) as Accepted.Joined
        assertTrue(auk.huddle.sync())
        val friend = auk.huddle.state.first().friends.single()
        val heard = mutableListOf<Message>()
        auk.huddle.plug { from, message -> if (from.id == friend.id) heard += message }
        val tide = CardSong("Tide Line", "Kit Calloway", "Harbour Glass", 201_000)

        assertEquals(PostAnswer.POSTED, wren.huddle.post(joined.friend.id) { id, at -> Message.CampSignal(id, at, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.INVITE, song = tide, startedAt = at) })
        assertTrue(auk.huddle.sync())
        assertEquals(listOf(CampSignalType.INVITE to "Y2FtcC1vbmUtMTIzNDU2Nw"), heard.map { (it as Message.CampSignal).type to it.campId }, "the stand-in's invite reached Auk's Huddle")
        assertEquals(CampView(), auk.camp.view.value)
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

    private companion object {
        /** A song file's id, as long as the server's: a card with another is one with no file. */
        const val FILE = "song-file-paperlantern"

        /** The player gave its own background time back. */
        const val PLAYER_DONE = "the player's given back"

        /** As many as Dispatchers.IO runs at once. */
        const val IO_THREADS = 64

        val SENT = HttpAnswer.Answered(201, emptyMap(), "{}".encodeToByteArray())

        /** An upload's end in the background, its parts aside. */
        val ENDED = listOf("asked", "files/done", "messages/send", "given back")

        /** The size of a song of five parts, the last of them short. */
        const val FIVE_PARTS = 4 * FileSeal.PART_RECORDS * FileSeal.RECORD_BYTES + 10
    }
}
