package app.lyrify.huddle

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.lyrify.SecureRandom
import app.lyrify.stats.DriverSql
import io.ktor.http.HttpHeaders
import io.ktor.server.request.uri
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSRunLoop
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.posix.chmod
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The iPhone's Huddle graph (I2c-b) over a folder of its own: KJB's launch ([IosHuddleGraph.graph] with Info.plist and
 * the app's state as seams), where its files go, the push entry and its one writer, the front rule, the host it asks, and
 * an unreadable plays.db at launch (I2c-a's rule, end to end), and its idle Camp (U2h-a). On CI only, on the simulator.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HuddleGraphIosTest {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-graph-${Random.nextLong().toULong()}"
    private val graphs = mutableListOf<IosHuddleGraph>()
    private val asked = mutableListOf<String>()
    private val plist = mapOf("KJBHuddleHost" to "kjb-huddle.test", "KJBHuddleDomain" to "kjb.test", "CFBundleShortVersionString" to "4.6.0")
    private var startedAsked = 0

    /** No network: each request is noted and goes nowhere. */
    private val offline = object : HttpPort {
        override suspend fun exchange(request: HttpRequest): HttpAnswer = HttpAnswer.Unsent.also { asked += request.url }
    }

    private fun graph(host: String = "kjb-huddle.test", http: HttpPort = offline, retryMs: Long = 60_000) = IosHuddleGraph(folder, host, "kjb.test", "4.6.0", http, retryMs = retryMs).also { graphs += it }

    /** The process's graph as KJB's launch makes it, over [folder], with [info] as Info.plist and KJB [started] or not. */
    private fun launch(info: Map<String, String> = plist, started: Boolean = false, http: HttpPort = offline) = IosHuddleGraph.graph({ folder }, info::get, { http }) {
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

    /** The main queue, where the front rule lives, run until [done]; false when [within] passed first. */
    private fun mainUntil(within: Duration = 5.seconds, done: () -> Boolean): Boolean {
        val end = TimeSource.Monotonic.markNow() + within
        while (!done()) {
            if (end.hasPassedNow()) return false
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
    fun close() = runBlocking {
        IosHuddleGraph.made?.close()
        IosHuddleGraph.made = null
        graphs.forEach { it.close() }
        FileSystem.SYSTEM.deleteRecursively(folder)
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
    fun `the graph hears from the phone that its network is unmetered as Android's network callback does`() = runBlocking {
        val made = launch()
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
        val tested = IosHuddleGraph.graph({ folder }, plist::get, { offline }, arguments, debug = true) { false }
        assertTrue(tested.folder != folder && tested.folder.toString().startsWith(FileSystem.SYSTEM_TEMPORARY_DIRECTORY.toString()), tested.folder.toString())
        assertEquals(IosHuddleGraph.launchFolder(arguments(), debug = true), tested.folder, "the settings' folder too")
        assertNull(tested.huddle.state.first().name, "a new empty folder: no name from a launch before")
        assertNull(tested.socket)
        assertNull(tested.huddle.serverClock())
        assertEquals(emptyList(), asked, "nothing reached the graph's network")
        IosHuddleGraph.close()
        FileSystem.SYSTEM.deleteRecursively(tested.folder)

        val release = IosHuddleGraph.graph({ folder }, plist::get, { offline }, arguments, debug = false) { false }
        assertEquals(folder, release.folder)
        assertEquals("Rook", release.huddle.state.first().name)
        assertNotNull(release.socket)
        assertNull(release.huddle.serverClock())
        assertEquals(listOf("https://kjb-huddle.test/api/v1/clock"), asked)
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
        val wren = IosHuddleGraph(folder / "wren", "kjb-huddle.test", "kjb.test", "4.6.0", local(port)).also { graphs += it }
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
}
