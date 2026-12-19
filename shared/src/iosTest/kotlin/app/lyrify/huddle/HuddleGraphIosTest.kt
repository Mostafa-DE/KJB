package app.lyrify.huddle

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.lyrify.stats.DriverSql
import io.ktor.http.HttpHeaders
import io.ktor.server.request.uri
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The iPhone's Huddle graph (I2c-b) over a folder of its own: where its files go, the push entry, the host it asks, and
 * an unreadable plays.db at launch (I2c-a's rule, end to end). On CI only, on the simulator.
 */
class HuddleGraphIosTest {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-graph-${Random.nextLong().toULong()}"
    private val graphs = mutableListOf<IosHuddleGraph>()
    private val asked = mutableListOf<String>()

    /** No network: each request is noted and goes nowhere. */
    private val offline = object : HttpPort {
        override suspend fun exchange(request: HttpRequest): HttpAnswer = HttpAnswer.Unsent.also { asked += request.url }
    }

    private fun graph(host: String = "kjb-huddle.test", http: HttpPort = offline) = IosHuddleGraph(folder, host, "kjb.test", "4.6.0", http).also { graphs += it }

    @OptIn(ExperimentalForeignApi::class)
    private fun excluded(path: Path): Boolean? =
        (NSURL.fileURLWithPath(path.toString()).resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)?.get(NSURLIsExcludedFromBackupKey) as? NSNumber)?.boolValue

    @AfterTest
    fun close() = runBlocking {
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
    fun `a push token is kept and a null token clears it`() = runBlocking<Unit> {
        val made = graph().also { IosHuddleGraph.made = it }

        pushToken("token-wren")
        assertEquals("token-wren", withTimeoutOrNull(5_000) { made.huddle.state.first { it.push != null } }?.push)
        pushToken(null)
        assertNotNull(withTimeoutOrNull(5_000) { made.huddle.state.first { it.push == null } }, "cleared")
    }

    @Test
    fun `the history writes into plays db in Application Support`() = runBlocking {
        assertTrue(IosHuddleGraph.kjbFolder().toString().endsWith("/Library/Application Support/KJB"), IosHuddleGraph.kjbFolder().toString())
        val card = Sent("m1", "f1", 4_000, Card(CardKind.SONG, listOf(CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)), note = "for the drive"))

        assertTrue(graph().history.keep(listOf(card), emptyList(), 0))
        assertEquals(listOf<KeptCard>(card), SqlHuddleLog(DriverSql(BundledSQLiteDriver(), (folder / "plays.db").toString())).cards(0, 10))
    }

    @Test
    fun `the graph asks the configured host`() = serve({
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

        assertEquals(1.8e12, graph(http = local).huddle.serverClock()?.serverMs)
        assertEquals(listOf("/api/v1/clock KJB/4.6.0 ( https://github.com/Mostafa-DE/KJB )"), asked)
    }

    @Test
    fun `an unreadable plays db at launch is kept aside and Huddle starts`() = runBlocking {
        val junk = ByteArray(8_192) { (it * 31 + 7).toByte() }
        FileSystem.SYSTEM.createDirectories(folder)
        FileSystem.SYSTEM.write(folder / "plays.db") { write(junk) }
        val made = graph()

        assertEquals(emptyList(), made.history.cards(0, 10))
        assertTrue(made.huddle.setName("Auk"))
        val names = FileSystem.SYSTEM.list(folder).map { it.name }.filter { it.startsWith("plays") && !it.endsWith("-wal") && !it.endsWith("-shm") }.sorted()
        assertEquals(listOf("plays.db", "plays.db-started-over"), names.drop(1), "$names")
        assertTrue(names.first().matches(Regex("""plays-unreadable-\d+\.db""")), "$names")
        assertContentEquals(junk, FileSystem.SYSTEM.read(folder / names.first()) { readByteArray() })
    }
}
