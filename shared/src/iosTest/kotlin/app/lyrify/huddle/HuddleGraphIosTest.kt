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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import kotlin.concurrent.Volatile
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
 * the app's state as seams), where its files go, the wake-up address over a stand-in for Swift's Firebase, the front rule,
 * the host it asks, and an unreadable plays.db at launch (I2c-a's rule, end to end). On CI only, on the simulator.
 */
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

        /** The address told by itself once more as a delete is done, before its answer. */
        @Volatile
        var lastTold: String? = null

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
                lastTold?.let(::pushToken)
                pushToken(null)
            }
            steps += "delete"
            answer(error)
        }
    }

    private val firebase = StandInFirebase()

    private fun graph(host: String = "kjb-huddle.test", http: HttpPort = offline) = IosHuddleGraph(folder, host, "kjb.test", "4.6.0", http).also { graphs += it }

    /** The process's graph as KJB's launch makes it, over [folder], with [info] as Info.plist and KJB [started] or not. */
    private fun launch(info: Map<String, String> = plist, started: Boolean = false, http: HttpPort = offline) = IosHuddleGraph.graph({ folder }, info::get, { http }) {
        startedAsked++
        started
    }

    /** The main queue, where the front rule lives, run until [done]; false when [within] passed first. */
    private fun mainUntil(within: Duration = 10.seconds, done: () -> Boolean): Boolean {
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
        assertTrue(mainUntil { made.socket.wanted }, "KJB started: Huddle syncs")
        assertSame(made, IosHuddleGraph.graph({ folder }, plist::get, { offline }) {
            startedAsked++
            true
        }, "the push entry's graph")
        post(UIApplicationWillEnterForegroundNotification)
        assertFalse(mainUntil(500.milliseconds) { startedAsked > 1 }, "the front rule is installed once")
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
        assertFalse(made.socket.wanted)

        post(UIApplicationWillEnterForegroundNotification)
        assertTrue(mainUntil { made.socket.wanted }, "in the foreground")
        post(UIApplicationWillResignActiveNotification)
        assertFalse(mainUntil(500.milliseconds) { !made.socket.wanted }, "Control Center or a call banner keeps the sync")
        post(UIApplicationDidEnterBackgroundNotification)
        assertTrue(mainUntil { !made.socket.wanted }, "in the background")
    }

    /** The state huddle.json holds from a run before. */
    private fun stored(push: String?, vararg friends: String) {
        FileSystem.SYSTEM.createDirectories(folder / "huddle")
        val key = HuddleCrypto.encode(ByteArray(32))
        FileSystem.SYSTEM.write(folder / "huddle" / "huddle.json") {
            writeUtf8(HuddleJson.encode(HuddleState(name = "Wren", self = "s-wren", level = Messages.LEVEL, friends = friends.map { Friend("f-$it", it, "out-$it", "in-$it", key, key, "join-$it", addedAt = 1) }, push = push)))
        }
    }

    /** huddle.json's address once it is [push]; huddle.json not to be read at first may be read again up to 16 s later. */
    private suspend fun IosHuddleGraph.addressed(push: String) {
        assertNotNull(withTimeoutOrNull(20_000) { huddle.state.first { it.push == push } }, "not $push: ${huddle.state.first().push}, asked ${firebase.steps}")
    }

    @Test
    fun `KJB with no friend asks Firebase and Apple for nothing at its start nor back in front`() = runBlocking {
        val made = launch(started = true, http = online)
        startHuddle(firebase)
        assertTrue(mainUntil { made.socket.wanted && made.address != null }, "KJB started")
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
        startHuddle(firebase)
        assertTrue(made.huddle.setName("Wren"))
        val rook = (made.huddle.accept(checkNotNull(made.huddle.parse(link("kjb-huddle.test")))) as Accepted.Joined).friend
        made.addressed("wren-1")
        assertEquals(listOf("start", "delete", "start", "register", "token"), firebase.steps.take(5))
        assertNotNull(withTimeoutOrNull(10_000) { made.huddle.state.first { it.outbox.isEmpty() } }, "not told")

        assertTrue(made.huddle.remove(rook.id))
        assertTrue(mainUntil { firebase.deletes == 2 && firebase.address == null }, "not deleted: ${firebase.steps}")
        val asked = firebase.steps.count { it == "token" }
        assertFalse(mainUntil(1.seconds) { firebase.steps.count { it == "token" } > asked }, "asked for one with no friend")
        assertNull(made.huddle.state.first().push)

        assertTrue(made.huddle.accept(checkNotNull(made.huddle.parse(link("kjb-huddle.test")))) is Accepted.Joined)
        made.addressed("wren-2")
    }

    @Test
    fun `a new phone whose delete fails at first tells its first friend an address once KJB is opened again`() = runBlocking {
        val made = launch(http = online)
        firebase.fails = 4
        startHuddle(firebase)
        assertTrue(made.huddle.setName("Wren"))
        assertTrue(made.huddle.accept(checkNotNull(made.huddle.parse(link("kjb-huddle.test")))) is Accepted.Joined)
        assertTrue(mainUntil { firebase.deletes == 1 })
        assertFalse(mainUntil(500.milliseconds) { "token" in firebase.steps }, "asked before the delete was done")
        firebase.fails = null
        // The answer to the asking gets lost: Firebase's own telling of the address made brings it.
        firebase.answers = false
        post(UIApplicationWillEnterForegroundNotification)
        made.addressed("wren-1")
        assertEquals(2, firebase.deletes)
    }

    @Test
    fun `KJB with friends starts Firebase as it is launched and tells them an address Firebase changed meanwhile`() = runBlocking {
        stored("wren-old", "Kit")
        firebase.address = "wren-new"
        launch(http = online).also { startHuddle(firebase) }.addressed("wren-new")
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
        startHuddle(firebase)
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
        startHuddle(firebase)
        assertTrue(mainUntil { firebase.deletes == 1 })
        assertFalse(mainUntil(1.seconds) { runBlocking { made.huddle.state.first().push != null } }, "the old address is kept again")
        firebase.fails = null
        post(UIApplicationWillEnterForegroundNotification)
        made.addressed("wren-1")
        assertEquals(2, firebase.deletes)
    }

    @Test
    fun `an address Firebase tells just before its delete is done is not kept after it`() = runBlocking {
        stored(null, "Kit")
        firebase.lastTold = "wren-old"
        // No new address is made meanwhile, which would take the old one's place.
        firebase.apple = false
        val made = launch(http = online)
        startHuddle(firebase)
        assertTrue(mainUntil { firebase.deletes == 1 }, "not deleted: ${firebase.steps}")
        assertFalse(mainUntil(1.seconds) { runBlocking { made.huddle.state.first().push != null } }, "the deleted address is kept")
        firebase.apple = true
        post(UIApplicationWillEnterForegroundNotification)
        made.addressed("wren-1")
    }

    @Test
    fun `an address Firebase changes by itself is told and none told changes nothing`() = runBlocking {
        stored("wren-old", "Kit")
        firebase.address = "wren-old"
        val made = launch(http = online)
        startHuddle(firebase)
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
        startHuddle(firebase)
        assertTrue(mainUntil { firebase.steps.isNotEmpty() }, "not asked to start")
        assertFalse(mainUntil(500.milliseconds) { firebase.steps.any { it != "start" } }, "asked ${firebase.steps}")
        assertEquals("wren-old", made.huddle.state.first().push)
    }

    @Test
    fun `the history writes into plays db in Application Support`() = runBlocking {
        assertTrue(IosHuddleGraph.kjbFolder().toString().endsWith("/Library/Application Support/KJB"), IosHuddleGraph.kjbFolder().toString())
        val card = Sent("m1", "f1", 4_000, Card(CardKind.SONG, listOf(CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)), note = "for the drive"))

        assertTrue(graph().history.keep(listOf(card), emptyList(), 0))
        assertEquals(listOf<KeptCard>(card), SqlHuddleLog(DriverSql(BundledSQLiteDriver(), (folder / "plays.db").toString())).cards(0, 10))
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
        // The stand-in speaks plain HTTP on 127.0.0.1: only the configured host's requests are sent there.
        val local = object : HttpPort {
            override suspend fun exchange(request: HttpRequest): HttpAnswer = if (request.url.startsWith("https://kjb-huddle.test/")) {
                KtorHttp().exchange(HttpRequest(request.method, request.url.replace("https://kjb-huddle.test/", "http://127.0.0.1:$port/"), request.headers, request.body, request.connectMs, request.readMs, request.maxBytes, request.readsBodyOf))
            } else {
                HttpAnswer.Unsent.also { asked += request.url }
            }
        }

        assertEquals(1.8e12, launch(http = local).huddle.serverClock()?.serverMs)
        assertEquals(listOf("/api/v1/clock KJB/4.6.0 ( https://github.com/Mostafa-DE/KJB )"), asked)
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
