package app.lyrify.huddle

import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.lyrics.StuckConnection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Huddle's HTTP calls as huddle-server/API.md has them: what each sends, how each answer reads, retries and limits. */
@OptIn(ExperimentalCoroutinesApi::class)
class HuddleClientTest {
    private val host = "kjb-huddle.up.railway.app"
    private val box = "b".repeat(43)
    private val other = "c".repeat(43)

    /**
     * One answer: [code], [body] (with a length header of [length], its own by default) and a Retry-After of [retryAfter]
     * seconds (after one of [earlierRetryAfter]), or a network failure ([fails], [bodyFails] while its body is read).
     */
    private class Answer(
        val code: Int,
        val body: String = "",
        val fails: Boolean = false,
        val retryAfter: String? = null,
        val bodyFails: Boolean = false,
        val earlierRetryAfter: String? = null,
        val length: Long = body.length.toLong(),
    )

    private class FakeConnection(uri: URI, private val answer: Answer) : HttpURLConnection(uri.toURL()) {
        val headers = mutableMapOf<String, String>()
        val sent = ByteArrayOutputStream()

        override fun setRequestProperty(key: String, value: String) {
            headers[key] = value
        }

        override fun getOutputStream(): OutputStream {
            if (answer.fails) throw IOException("no network")
            return sent
        }

        override fun getResponseCode(): Int = if (answer.fails) throw IOException("no network") else answer.code

        override fun getInputStream(): InputStream = if (answer.code >= 400) throw IOException("an error") else body()

        override fun getErrorStream(): InputStream? = if (answer.code >= 400) body() else null

        private fun body(): InputStream = if (answer.bodyFails) object : InputStream() {
            override fun read(): Int = throw IOException("reset")
        } else ByteArrayInputStream(answer.body.toByteArray())

        /** The length its body streamed with ([setFixedLengthStreamingMode]); -1 for a body sent buffered. */
        val streamedLength: Long get() = if (fixedContentLength != -1) fixedContentLength.toLong() else fixedContentLengthLong

        override fun getContentLengthLong(): Long = answer.length

        // As Android's: the values of a name in the order they came, and getHeaderField the last of them.
        override fun getHeaderFields(): Map<String?, List<String>> =
            mapOf<String?, List<String>>("Retry-After" to listOfNotNull(answer.earlierRetryAfter, answer.retryAfter)).filterValues { it.isNotEmpty() }

        override fun getHeaderField(name: String): String? = answer.retryAfter.takeIf { name.equals("Retry-After", ignoreCase = true) }

        var disconnects = 0

        override fun disconnect() {
            disconnects++
        }

        override fun usingProxy(): Boolean = false

        override fun connect() = Unit

        fun json(): JsonObject = jsonObject(sent.toString(Charsets.UTF_8.name()))!!
    }

    private val opened = mutableListOf<FakeConnection>()

    /** The wall clock the client reads. */
    private var now = 1_700_000_000_000L

    /** The phone's monotonic clock, in nanos: the test's time, and a nano on at each reading. */
    private var ticks = 0L

    /** What the client logged. */
    private val logged = mutableListOf<String>()

    private fun TestScope.client(vararg answers: Answer): HuddleClient {
        val queue = answers.toMutableList()
        val http = UrlConnectionHttp(StandardTestDispatcher(testScheduler)) { uri -> FakeConnection(uri, queue.removeAt(0)).also { opened += it } }
        return HuddleClient(host, "KJB/test", http, clock = { now }, ticks = { ticks += 1; testScheduler.currentTime * 1_000_000 + ticks }, log = { logged += it })
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.content

    @Test
    fun `every call is a POST of JSON to the API on Huddle's host, with KJB's name, ids only in the body`() = runTest {
        assertTrue(client(Answer(201, """{"expiresAt":1}""")).createInvite("i".repeat(43), "o".repeat(43)))
        val call = opened.single()
        assertEquals("https://$host/api/v1/invites/create", call.url.toString())
        assertEquals("POST", call.requestMethod)
        assertEquals("application/json", call.headers["Content-Type"])
        assertEquals("KJB/test", call.headers["User-Agent"])
        assertFalse(call.instanceFollowRedirects)
        assertEquals("i".repeat(43), call.json().string("invite"))
        assertEquals("o".repeat(43), call.json().string("owner"))
    }

    @Test
    fun `an accept joins, finds the invite taken or expired, or gets no answer`() = runTest {
        val huddle = client(Answer(200, """{"acceptedAt":1}"""), Answer(409, """{"error":"already_accepted"}"""), Answer(404, """{"error":"not_found"}"""), Answer(500), Answer(0, fails = true))
        assertEquals(JoinAnswer.JOINED, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
        assertEquals("ZGF0YQ", opened[0].json().string("data"))
        assertEquals("https://$host/api/v1/invites/accept", opened[0].url.toString())
        assertEquals(JoinAnswer.TAKEN, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
        assertEquals(JoinAnswer.GONE, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
        assertEquals(JoinAnswer.NO_ANSWER, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
        assertEquals(JoinAnswer.NO_ANSWER, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
    }

    @Test
    fun `an accept tells an invite used from one taken, and a 404 that is not the server's not_found is no answer`() = runTest {
        val huddle = client(
            Answer(409, """{"error":"used"}"""),
            Answer(409, """{"error":"already_accepted"}"""),
            Answer(404, """{"error":"not_found"}"""),
            Answer(404),
            Answer(404, "<html>Not Found</html>"),
            Answer(404, """{"error":"gone"}"""),
        )
        assertEquals(JoinAnswer.USED, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
        assertEquals(JoinAnswer.TAKEN, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
        assertEquals(JoinAnswer.GONE, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
        assertEquals("a 404 from the edge, without the server's answer", JoinAnswer.NO_ANSWER, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
        assertEquals(JoinAnswer.NO_ANSWER, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
        assertEquals(JoinAnswer.NO_ANSWER, huddle.acceptInvite("i".repeat(43), "ZGF0YQ"))
    }

    @Test
    fun `an invite's status is gone only on the server's not_found, never on a 404 from the edge`() = runTest {
        val huddle = client(Answer(404), Answer(404, "<html>Not Found</html>"), Answer(404, """{"error":"not_found"}"""))
        assertNull(huddle.inviteStatus("o".repeat(43)))
        assertNull(huddle.inviteStatus("o".repeat(43)))
        assertEquals(InviteStatus.Gone, huddle.inviteStatus("o".repeat(43)))
    }

    @Test
    fun `an invite's status is waiting, accepted with its data, or gone`() = runTest {
        val huddle = client(
            Answer(200, """{"state":"waiting","expiresAt":5}"""),
            Answer(200, """{"state":"accepted","data":"ZGF0YQ","acceptedAt":1,"expiresAt":5}"""),
            Answer(404, """{"error":"not_found"}"""),
            Answer(200, """{"state":"later"}"""),
        )
        assertEquals(InviteStatus.Waiting, huddle.inviteStatus("o".repeat(43)))
        assertEquals(InviteStatus.Accepted("ZGF0YQ"), huddle.inviteStatus("o".repeat(43)))
        assertEquals(InviteStatus.Gone, huddle.inviteStatus("o".repeat(43)))
        assertNull(huddle.inviteStatus("o".repeat(43)))
        assertEquals("https://$host/api/v1/invites/status", opened[0].url.toString())
        assertEquals("o".repeat(43), opened[0].json().string("owner"))
    }

    @Test
    fun `a cancel says cancelled, accepted with its data, used or gone, a server before the route its own not_found, and any other 404 no answer`() = runTest {
        val huddle = client(
            Answer(200, """{"state":"cancelled"}"""),
            Answer(200, """{"state":"accepted","data":"ZGF0YQ"}"""),
            Answer(200, """{"state":"used"}"""),
            Answer(200, """{"state":"gone"}"""),
            Answer(404, """{"error":"not_found"}"""),
            Answer(404, "<html>Not Found</html>"),
            Answer(200, """{"state":"later"}"""),
        )
        assertEquals(CancelAnswer.Gone, huddle.cancelInvite("o".repeat(43)))
        assertEquals(CancelAnswer.Accepted("ZGF0YQ"), huddle.cancelInvite("o".repeat(43)))
        assertEquals(CancelAnswer.Used, huddle.cancelInvite("o".repeat(43)))
        assertEquals(CancelAnswer.Gone, huddle.cancelInvite("o".repeat(43)))
        assertEquals(CancelAnswer.NoRoute, huddle.cancelInvite("o".repeat(43)))
        assertNull(huddle.cancelInvite("o".repeat(43)))
        assertNull(huddle.cancelInvite("o".repeat(43)))
        assertEquals("https://$host/api/v1/invites/cancel", opened[0].url.toString())
        assertEquals("o".repeat(43), opened[0].json().string("owner"))
    }

    @Test
    fun `a send names its kind, and a full mailbox is a no, a busy server no answer`() = runTest {
        val huddle = client(
            Answer(201, """{"id":"17","sentAt":1,"expiresAt":2}"""),
            Answer(409, """{"error":"mailbox_full"}"""),
            Answer(413, """{"error":"too_large"}"""),
            Answer(429, """{"error":"rate_limited"}"""),
            Answer(0, fails = true),
        )
        assertEquals(PostAnswer.POSTED, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals("card", opened[0].json().string("kind"))
        assertEquals(box, opened[0].json().string("mailbox"))
        assertEquals("https://$host/api/v1/messages/send", opened[0].url.toString())
        assertEquals(PostAnswer.REFUSED, huddle.send(box, Kind.PLAY, "ZGF0YQ"))
        assertEquals("play", opened[1].json().string("kind"))
        assertEquals(PostAnswer.REFUSED, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.CARD, "ZGF0YQ"))
    }

    @Test
    fun `a 502 or a bare 503 while Railway restarts is tried once more, a full store is no answer for now`() = runTest {
        val huddle = client(Answer(502), Answer(201, """{"id":"1"}"""), Answer(503), Answer(503), Answer(503, """{"error":"storage_full"}"""))
        assertEquals(PostAnswer.POSTED, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        // The server takes messages again once it has cleared old ones: what waits to go stays.
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.PLAY, "ZGF0YQ"))
        assertEquals(5, opened.size)
    }

    @Test
    fun `after a 429 its own endpoint waits exactly its Retry-After, at most a day, and the others are asked as before`() = runTest {
        val huddle = client(
            Answer(429, """{"error":"rate_limited"}""", retryAfter = "120"),
            Answer(200, """{"now":1,"mailboxes":[]}"""),
            Answer(201, """{"id":"1"}"""),
            Answer(429, """{"error":"rate_limited"}""", retryAfter = "9999999"),
            Answer(201, """{"id":"2"}"""),
        )
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals("another endpoint is asked at once", emptyMap<String, List<Posted>>(), huddle.inbox(listOf(box)))
        now += 119_000
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals("asked while it waits: no call at all", 2, opened.size)
        assertTrue(logged.toString(), "huddle: messages/send not asked (retry_after, 1 s left)" in logged)
        now += 1_000
        assertEquals(PostAnswer.POSTED, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        now += 24 * 60 * 60_000L
        assertEquals("a wait longer than a day is a day", PostAnswer.POSTED, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals(5, opened.size)
    }

    @Test
    fun `a 429 on a now holds back nows only, never a card or a play`() = runTest {
        val huddle = client(Answer(429, """{"error":"rate_limited"}""", retryAfter = "600"), Answer(201, """{"id":"1"}"""), Answer(201, """{"id":"2"}"""))
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.NOW, "ZGF0YQ"))
        assertEquals("now", opened[0].json().string("kind"))
        assertEquals(PostAnswer.POSTED, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals(PostAnswer.POSTED, huddle.send(box, Kind.PLAY, "ZGF0YQ"))
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.NOW, "ZGF0YQ"))
        assertEquals("a now while it waits: no call", 3, opened.size)
    }

    @Test
    fun `a 429 on a play holds back plays only, never a card or a profile (they share a mailbox's window, plays have their own day's cap of bytes)`() = runTest {
        val huddle = client(Answer(429, """{"error":"rate_limited"}""", retryAfter = "600"), Answer(201, """{"id":"1"}"""), Answer(201, """{"id":"2"}"""))
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.PLAY, "ZGF0YQ"))
        assertEquals(PostAnswer.POSTED, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals(PostAnswer.POSTED, huddle.send(box, Kind.PROFILE, "ZGF0YQ"))
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.PLAY, "ZGF0YQ"))
        assertEquals("a play while it waits: no call", 3, opened.size)
    }

    @Test
    fun `a held read asks the server to wait, gives it that and 15 s more, and waits out here a server that answers at once with nothing`() = runTest {
        val huddle = client(
            Answer(200, """{"now":1,"mailboxes":[{"mailbox":"$box","messages":[],"more":false}]}"""),
            Answer(200, """{"now":1,"mailboxes":[{"mailbox":"$box","messages":[{"id":"3","kind":"now","data":"YQ","sentAt":1}],"more":false}]}"""),
            Answer(200, """{"now":1,"mailboxes":[{"mailbox":"$box","messages":[],"more":false}]}"""),
        )
        assertEquals(emptyMap<String, List<Posted>>(), huddle.inbox(listOf(box), waitMs = 25_000))
        assertEquals("25000", opened[0].json().string("wait"))
        assertEquals(40_000, opened[0].readTimeout)
        assertEquals("an old server answered at once: the wait is waited out here", 25_000L, testScheduler.currentTime)
        assertEquals(mapOf(box to listOf(Posted(3, "YQ", now))), huddle.inbox(listOf(box), waitMs = 25_000))
        assertEquals("something came: at once", 25_000L, testScheduler.currentTime)
        assertEquals(emptyMap<String, List<Posted>>(), huddle.inbox(listOf(box)))
        assertNull("no wait asked", opened[2].json()["wait"])
        assertEquals(15_000, opened[2].readTimeout)
        assertEquals(25_000L, testScheduler.currentTime)
    }

    @Test
    fun `a held read that came back empty waits out the rest on the phone's monotonic clock, whatever the wall clock does`() = runTest {
        // Council c2 (Claude): a wall clock set back during the read made KJB wait that much longer, and one set on waited none.
        val empty = """{"now":1,"mailboxes":[{"mailbox":"$box","messages":[],"more":false}]}"""
        for (jump in listOf(-3_600_000L, 3_600_000L)) {
            val http = UrlConnectionHttp(StandardTestDispatcher(testScheduler)) { uri ->
                now += jump
                FakeConnection(uri, Answer(200, empty))
            }
            val huddle = HuddleClient(host, "KJB/test", http, clock = { now }, ticks = { testScheduler.currentTime * 1_000_000 })
            val began = testScheduler.currentTime
            assertEquals(emptyMap<String, List<Posted>>(), huddle.inbox(listOf(box), waitMs = 25_000))
            assertEquals("$jump", 25_000L, testScheduler.currentTime - began)
        }
    }

    @Test
    fun `the inbox reads every mailbox in one call and follows more with after`() = runTest {
        val huddle = client(
            Answer(200, """{"now":1,"mailboxes":[{"mailbox":"$box","messages":[{"id":"3","kind":"card","data":"YQ","sentAt":1},{"id":"x","kind":"card","data":"Yg","sentAt":1}],"more":true},{"mailbox":"$other","messages":[],"more":false}]}"""),
            Answer(200, """{"now":2,"mailboxes":[{"mailbox":"$box","messages":[{"id":"9","kind":"play","data":"Yw","sentAt":2}],"more":false}]}"""),
        )
        assertEquals(mapOf(box to listOf(Posted(3, "YQ", now), Posted(9, "Yw", now))), huddle.inbox(listOf(box, other)))
        val first = opened[0].json()["mailboxes"] as JsonArray
        assertEquals(listOf(box, other), first.map { (it as JsonObject).string("mailbox") })
        assertNull((first[0] as JsonObject)["after"])
        val second = (opened[1].json()["mailboxes"] as JsonArray).single() as JsonObject
        assertEquals(box, second.string("mailbox"))
        assertEquals("x", second.string("after"))
        assertEquals("each page says this phone acks plays, so no after lets one go before it is kept (D12)", listOf(JsonArray(listOf(JsonPrimitive("plays")))).let { it + it }, opened.map { it.json()["acks"] })
    }

    @Test
    fun `the inbox asks each box after the seq given, and dates a message by the server's clock on this phone's`() = runTest {
        // The server's clock is 2 minutes behind this phone's: the now it got a minute ago is a minute old all the same.
        now = 1_700_000_120_000L
        val huddle = client(
            Answer(200, """{"now":1700000000000,"mailboxes":[{"mailbox":"$box","messages":[{"id":"8","kind":"now","data":"YQ","sentAt":1699999940000}],"more":false},{"mailbox":"$other","messages":[],"more":false}]}"""),
        )
        assertEquals(mapOf(box to listOf(Posted(8, "YQ", now - 60_000))), huddle.inbox(listOf(box, other), after = mapOf(box to 7L)))
        val asked = opened[0].json()["mailboxes"] as JsonArray
        assertEquals("7", (asked[0] as JsonObject).string("after"))
        assertNull((asked[1] as JsonObject)["after"])
    }

    @Test
    fun `the inbox's answer says the server's clock, which runs on by the time since boot, never this phone's clock, and no other answer says it`() = runTest {
        val time = ServerTime { testScheduler.currentTime * 1_000_000 }
        val queue = mutableListOf(
            Answer(0, fails = true),
            Answer(503, """{"error":"busy","now":1800000000000}"""),
            Answer(200, """{"now":1700000500000}"""),
            Answer(200, """{"now":1700000000000,"mailboxes":[{"mailbox":"$box","messages":[],"more":false}]}"""),
        )
        val http = UrlConnectionHttp(StandardTestDispatcher(testScheduler)) { uri -> FakeConnection(uri, queue.removeAt(0)).also { opened += it } }
        val huddle = HuddleClient(host, "KJB/test", http, clock = { now }, ticks = { testScheduler.currentTime * 1_000_000 }, time = time)
        assertNull(huddle.inbox(listOf(box)))
        assertNull("no answer", time.now())
        assertNull(huddle.inbox(listOf(box)))
        assertNull("refused", time.now())
        testScheduler.advanceTimeBy(120_000)
        huddle.serverClock()
        assertNull("the Camp's clock call is its own", time.now())
        testScheduler.advanceTimeBy(120_000)
        assertEquals(emptyMap<String, List<Posted>>(), huddle.inbox(listOf(box)))
        assertEquals(1_700_000_000_000L, time.now())
        now += 400 * 86_400_000L
        testScheduler.advanceTimeBy(5_000)
        assertEquals(1_700_000_005_000L, time.now())
    }

    @Test
    fun `a later inbox page that gets no answer keeps the pages read`() = runTest {
        val huddle = client(
            Answer(200, """{"now":1,"mailboxes":[{"mailbox":"$box","messages":[{"id":"3","kind":"play","data":"YQ","sentAt":1}],"more":true}]}"""),
            Answer(0, fails = true),
        )
        assertEquals(mapOf(box to listOf(Posted(3, "YQ", now))), huddle.inbox(listOf(box)))
    }

    @Test
    fun `a message without its data is left out, and a mailbox with nothing readable is not in the inbox`() = runTest {
        val huddle = client(
            Answer(200, """{"now":1,"mailboxes":[{"mailbox":"$box","messages":[{"id":"3","kind":"card","sentAt":1}],"more":false},{"mailbox":"$other","messages":[{"id":"4","kind":"card","data":"YQ","sentAt":1}],"more":false}]}"""),
        )
        assertEquals(mapOf(other to listOf(Posted(4, "YQ", now))), huddle.inbox(listOf(box, other)))
    }

    @Test
    fun `no answer to the inbox is null, never an empty inbox`() = runTest {
        assertNull(client(Answer(0, fails = true)).inbox(listOf(box)))
        assertNull(client(Answer(200, "not json")).inbox(listOf(box)))
        assertNull(client(Answer(301)).inbox(listOf(box)))
    }

    @Test
    fun `acks, deletes and drops send what the API asks`() = runTest {
        val huddle = client(Answer(200, """{"deleted":2}"""), Answer(200, """{"deleted":1}"""), Answer(200, """{"deleted":4}"""), Answer(500), Answer(400))
        assertTrue(huddle.ack(mapOf(box to 17L)))
        val ack = (opened[0].json()["acks"] as JsonArray).single() as JsonObject
        assertEquals(box, ack.string("mailbox"))
        assertEquals("17", ack.string("upTo"))
        assertEquals("https://$host/api/v1/messages/ack", opened[0].url.toString())
        assertTrue(huddle.deleteInvite("o".repeat(43)))
        assertEquals("https://$host/api/v1/invites/delete", opened[1].url.toString())
        assertEquals(PostAnswer.POSTED, huddle.dropBoxes(listOf(box, other)))
        assertEquals(listOf(box, other), (opened[2].json()["mailboxes"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals("https://$host/api/v1/mailboxes/delete", opened[2].url.toString())
        assertEquals(PostAnswer.NO_ANSWER, huddle.dropBoxes(listOf(box)))
        // Council c2 round 2 (Claude): a drop the server will never take was asked again at every sync.
        assertEquals("the server's no, for good", PostAnswer.REFUSED, huddle.dropBoxes(listOf(box)))
    }

    @Test
    fun `a mailbox drop the server answered 401, 403, 404 or 410 is refused for good, a 408, a 429 or those without its error is no answer`() = runTest {
        // Council c2 round 3 (Claude): the server's no was asked every sync. A 404 without the server's not_found never reached
        // it (Railway's edge, as for an accept, Grok), nor did a 401/403/410 with no error of its own (a captive portal's
        // page, c2 r4): asked again, or the friend's boxes stay till they expire.
        val error = """{"error":"forbidden"}"""
        val huddle = client(
            Answer(401, error), Answer(403, error), Answer(404, """{"error":"not_found"}"""), Answer(410, error),
            Answer(408), Answer(429), Answer(404), Answer(401, "<html>Sign in</html>"), Answer(403), Answer(410),
        )
        listOf(401, 403, 404, 410).forEach { code -> assertEquals("$code", PostAnswer.REFUSED, huddle.dropBoxes(listOf(box))) }
        listOf(408, 429, 404, 401, 403, 410).forEach { code -> assertEquals("$code", PostAnswer.NO_ANSWER, huddle.dropBoxes(listOf(box))) }
    }

    @Test
    fun `nothing to ask is no call at all`() = runTest {
        val huddle = client()
        assertEquals(emptyMap<String, List<Posted>>(), huddle.inbox(emptyList()))
        assertTrue(huddle.ack(emptyMap()))
        assertEquals(PostAnswer.POSTED, huddle.dropBoxes(emptyList()))
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `an answer longer than any the server gives is no answer, and says so in the log`() = runTest {
        val huge = """{"now":1,"mailboxes":[{"mailbox":"$box","messages":[{"id":"1","kind":"card","data":"${"A".repeat(3 * 1024 * 1024)}","sentAt":1}],"more":false}]}"""
        assertNull(client(Answer(200, huge)).inbox(listOf(box)))
        assertEquals(listOf("huddle: messages/inbox answer too long"), logged)
    }

    @Test
    fun `a send with a friend's wake-up address names it, and the server's answer that it is gone reads so`() = runTest {
        val push = "cXk1:APA91b" + "Qx_7-z".repeat(25)
        val huddle = client(
            Answer(201, """{"id":"17","sentAt":1,"expiresAt":2,"wake":"sent"}"""),
            Answer(201, """{"id":"18","sentAt":1,"expiresAt":2,"wake":"gone"}"""),
            Answer(201, """{"id":"19","sentAt":1,"expiresAt":2,"wake":"skipped"}"""),
            Answer(201, """{"id":"20","sentAt":1,"expiresAt":2}"""),
        )
        assertEquals(PostAnswer.POSTED, huddle.send(box, Kind.CARD, "ZGF0YQ", wake = push))
        assertEquals(push, opened[0].json().string("wake"))
        assertEquals(PostAnswer.WAKE_GONE, huddle.send(box, Kind.SIGNAL, "ZGF0YQ", wake = push))
        assertEquals("signal", opened[1].json().string("kind"))
        assertEquals(PostAnswer.POSTED, huddle.send(box, Kind.CARD, "ZGF0YQ", wake = push))
        assertEquals(PostAnswer.POSTED, huddle.send(box, Kind.CAMP, "ZGF0YQ"))
        assertEquals("camp", opened[3].json().string("kind"))
        assertFalse("no address, no wake field", "wake" in opened[3].json())
    }

    @Test
    fun `the server's clock is read with the phone's monotonic clock around it, and no answer is none`() = runTest {
        val huddle = client(Answer(200, """{"now":1700000000123.5}"""), Answer(500), Answer(200, """{"now":"soon"}"""))
        val sample = huddle.serverClock()!!
        assertEquals("https://$host/api/v1/clock", opened[0].url.toString())
        assertEquals(JsonObject(emptyMap()), opened[0].json())
        assertEquals(1_700_000_000_123.5, sample.serverMs, 0.0)
        assertTrue("asked before, back after", sample.sentNanos < sample.backNanos)
        assertNull(huddle.serverClock())
        assertNull(huddle.serverClock())
    }
    // Song files (spec 3.2, huddle-server/API.md "Song files")

    @Test
    fun `a song file is made, granted, finished, fetched, acknowledged and deleted by its routes`() = runTest {
        val owner = "o".repeat(43)
        val file = "F".repeat(22)
        val huddle = client(
            Answer(201, """{"file":"$file","parts":2,"expiresAt":9,"urls":["https://b.example/f/$file/0000?s","https://b.example/f/$file/0001?s"]}"""),
            Answer(413, """{"error":"too_large"}"""),
            Answer(200, """{"expiresAt":9}"""),
            Answer(409, """{"error":"too_many_recipients"}"""),
            Answer(404, """{"error":"gone"}"""),
            Answer(409, """{"error":"incomplete","missing":[1],"urls":["https://b.example/f/$file/0001?t"]}"""),
            Answer(200, "{}"),
            Answer(200, """{"size":1048577,"parts":2,"expiresAt":9,"complete":false,"urls":["https://b.example/a","https://b.example/b"]}"""),
            Answer(404, """{"error":"gone"}"""),
            Answer(200, "{}"),
            Answer(200, """{"deleted":1}"""),
            Answer(0, fails = true),
        )
        val made = huddle.createFile(owner, 1_048_577, listOf(FileRecipient(box, "t".repeat(43))))
        assertEquals(FileMade.Made(file, 2, 9, listOf("https://b.example/f/$file/0000?s", "https://b.example/f/$file/0001?s")), made)
        assertEquals("https://$host/api/v1/files/create", opened[0].url.toString())
        assertEquals(owner, opened[0].json().string("owner"))
        assertEquals("1048577", opened[0].json().string("size"))
        val recipient = (opened[0].json()["recipients"] as JsonArray).single() as JsonObject
        assertEquals(box, recipient.string("mailbox"))
        assertEquals("t".repeat(43), recipient.string("token"))
        assertEquals(FileMade.Refused("too_large"), huddle.createFile(owner, 1, listOf(FileRecipient(box, "t".repeat(43)))))

        assertEquals(FileGrant.GRANTED, huddle.grantFile(owner, file, FileRecipient(other, "u".repeat(43))))
        assertEquals("https://$host/api/v1/files/grant", opened[2].url.toString())
        assertEquals(other, opened[2].json().string("mailbox"))
        assertEquals(file, opened[2].json().string("file"))
        assertEquals(FileGrant.FULL, huddle.grantFile(owner, file, FileRecipient(other, "u".repeat(43))))
        assertEquals(FileGrant.GONE, huddle.grantFile(owner, file, FileRecipient(other, "u".repeat(43))))

        assertEquals(FileDone.Missing(listOf(1), listOf("https://b.example/f/$file/0001?t")), huddle.doneFile(owner, file))
        assertEquals("https://$host/api/v1/files/done", opened[5].url.toString())
        assertEquals(FileDone.Complete, huddle.doneFile(owner, file))

        assertEquals(FileLinks.Ready(1_048_577, 2, 9, complete = false, urls = listOf("https://b.example/a", "https://b.example/b")), huddle.downloadFile(file, "t".repeat(43)))
        assertEquals("t".repeat(43), opened[7].json().string("token"))
        assertEquals(FileLinks.Gone, huddle.downloadFile(file, "t".repeat(43)))
        assertTrue(huddle.ackFile(file, "t".repeat(43)))
        assertEquals("https://$host/api/v1/files/ack", opened[9].url.toString())
        assertTrue(huddle.deleteFile(owner, file))
        assertEquals("https://$host/api/v1/files/delete", opened[10].url.toString())
        assertEquals(FileLinks.NoAnswer, huddle.downloadFile(file, "t".repeat(43)))
    }

    @Test
    fun `a part goes to the bucket's link as it is, and comes back by range, only over HTTPS`() = runTest {
        val huddle = client(Answer(200), Answer(206, "abc"), Answer(404), Answer(0, fails = true))
        val link = "https://songs-1a2b.storage.example/f/${"F".repeat(22)}/0000?X-Amz-Signature=abc"
        assertEquals(200, huddle.put(link, byteArrayOf(1, 2, 3)))
        assertEquals(link, opened[0].url.toString())
        assertEquals("PUT", opened[0].requestMethod)
        assertArrayEquals(byteArrayOf(1, 2, 3), opened[0].sent.toByteArray())
        assertFalse("the link is signed for no header of KJB's", "Content-Type" in opened[0].headers)

        val got = huddle.get(link, 65_552, 131_103)!!
        assertEquals(206, got.status)
        assertEquals("abc", got.bytes.decodeToString())
        assertEquals("GET", opened[1].requestMethod)
        assertEquals("bytes=65552-131103", opened[1].headers["Range"])
        assertEquals(404, huddle.get(link, 0, 1)!!.status)
        assertNull(huddle.get(link, 0, 1))

        assertNull(huddle.put("http://songs.example/f/x/0000", byteArrayOf(1)))
        assertNull(huddle.get("file:///data/x", 0, 1))
        assertEquals("no connection for a link that is not HTTPS", 4, opened.size)
        assertTrue("no link in the log", logged.none { "songs-1a2b" in it || "X-Amz" in it })
    }

    @Test
    fun `a part's PUT and its GET go under KJB's own User-Agent, as every call does`() = runTest {
        val huddle = client(Answer(200), Answer(206, "abc"))
        val link = "https://songs-1a2b.storage.example/f/${"F".repeat(22)}/0000?X-Amz-Signature=abc"
        huddle.put(link, byteArrayOf(1, 2, 3))
        huddle.get(link, 0, 2)
        assertEquals(listOf("KJB/test", "KJB/test"), opened.map { it.headers["User-Agent"] })
        assertEquals("bytes=0-2", opened[1].headers["Range"])
    }

    @Test
    fun `a part's PUT and its GET over the app's own connection name KJB alone, no phone and none of its languages`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(200).build())
            server.enqueue(MockResponse.Builder().code(206).body("abc").build())
            // The stand-in has no HTTPS, which a link must be: its own address is opened in the link's place.
            val http = UrlConnectionHttp { uri -> URI(server.url(uri.rawPath).toString()).toURL().openConnection() as HttpURLConnection }
            val huddle = HuddleClient(host, "KJB/test", http, clock = { now }, ticks = System::nanoTime)
            assertEquals(200, huddle.put("https://songs-1a2b.storage.example/f/0000", byteArrayOf(1, 2, 3)))
            assertEquals("abc", huddle.get("https://songs-1a2b.storage.example/f/0000", 0, 2)?.bytes?.decodeToString())
            for (method in listOf("PUT", "GET")) {
                val request = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals(method, request.method)
                assertEquals(method, "KJB/test", request.headers["User-Agent"])
                assertNull("$method: the phone's languages", request.headers["Accept-Language"])
            }
        }
    }

    @Test
    fun `the HTTP port sends what it is asked and reads the status, headers and body, following no redirect`() = runBlocking {
        // T-A7-1: UrlConnectionHttp against a stand-in server.
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(201).addHeader("Retry-After", "7").body("""{"ok":true}""").build())
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", server.url("/elsewhere").toString()).body("moved").build())
            val headers = mapOf("Content-Type" to "application/json", "User-Agent" to "KJB/test")
            val body = """{"invite":"i"}""".encodeToByteArray()
            val made = UrlConnectionHttp().exchange(HttpRequest("POST", server.url("/api/v1/invites/create").toString(), headers, body, 1_000, 1_000, 1_024) { true })
            val request = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("POST", request.method)
            assertEquals("/api/v1/invites/create", request.url.encodedPath)
            assertEquals("application/json", request.headers["Content-Type"])
            assertEquals("KJB/test", request.headers["User-Agent"])
            assertNull("the phone's languages", request.headers["Accept-Language"])
            assertEquals("${body.size}", request.headers["Content-Length"])
            assertArrayEquals(body, request.body?.toByteArray())
            made as HttpAnswer.Answered
            assertEquals(201, made.status)
            assertEquals("7", made.headers["retry-after"])
            assertEquals("""{"ok":true}""", made.body?.decodeToString())

            val moved = UrlConnectionHttp().exchange(HttpRequest("GET", server.url("/f").toString(), emptyMap(), null, 1_000, 1_000, 1_024) { it != 302 })
            moved as HttpAnswer.Answered
            assertEquals(302, moved.status)
            assertEquals("a body the request does not read", 0, moved.body?.size)
            assertEquals("not followed", 2, server.requestCount)
        }
    }

    @Test
    fun `the HTTP port reads an error's body, reads none past its limit, and tells no answer from nothing sent`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(404).body("""{"error":"not_found"}""").build())
            server.enqueue(MockResponse.Builder().code(200).body("a".repeat(2_048)).build())
            server.enqueue(MockResponse.Builder().code(200).headersDelay(2, TimeUnit.SECONDS).build())
            fun ask(url: String = server.url("/x").toString(), readMs: Int = 1_000) = HttpRequest("GET", url, emptyMap(), null, 1_000, readMs, 1_024) { true }
            val error = UrlConnectionHttp().exchange(ask()) as HttpAnswer.Answered
            assertEquals(404, error.status)
            assertEquals("""{"error":"not_found"}""", error.body?.decodeToString())
            assertNull("longer than its limit", (UrlConnectionHttp().exchange(ask()) as HttpAnswer.Answered).body)
            val late = UrlConnectionHttp().exchange(ask(readMs = 300))
            assertEquals("SocketTimeoutException", (late as HttpAnswer.Failed).cause)
            assertEquals(HttpAnswer.Unsent, UrlConnectionHttp().exchange(ask("https:///no-host")))
            assertEquals(HttpAnswer.Unsent, UrlConnectionHttp().exchange(ask("not a url")))
        }
        val closed = ServerSocket(0).use { it.localPort }
        val refused = UrlConnectionHttp().exchange(HttpRequest("GET", "http://127.0.0.1:$closed/x", emptyMap(), null, 1_000, 1_000, 1_024) { true })
        assertEquals("ConnectException", (refused as HttpAnswer.Failed).cause)
    }

    @Test
    fun `each exchange blocks on the IO dispatcher it was given, never the caller's thread`() = runBlocking {
        // Pinned before A7 moved the client (lead): HttpURLConnection's blocking calls stay off the caller's thread.
        val link = "https://songs-1a2b.storage.example/f/${"F".repeat(22)}/0000?X-Amz-Signature=abc"
        val answers = mutableListOf(Answer(201, """{"expiresAt":1}"""), Answer(200), Answer(206, "abc"))
        val threads = mutableListOf<String>()
        Executors.newSingleThreadExecutor { Thread(it, "huddle-io") }.asCoroutineDispatcher().use { io ->
            val huddle = HuddleClient(host, "KJB/test", UrlConnectionHttp(io) { uri ->
                threads += Thread.currentThread().name.substringBefore(" @")
                FakeConnection(uri, answers.removeAt(0))
            }, clock = { now }, ticks = System::nanoTime)
            assertTrue(huddle.createInvite("i".repeat(43), "o".repeat(43)))
            assertEquals(200, huddle.put(link, byteArrayOf(1)))
            assertEquals(206, huddle.get(link, 0, 2)?.status)
        }
        assertEquals(listOf("huddle-io", "huddle-io", "huddle-io"), threads)
    }

    @Test
    fun `a part's PUT reads no answer, an API redirect's is not read, and a range reads whatever came`() = runTest {
        // Pinned before A7 (lead): each body is read where it was, so one that fails to read fails only the calls that read it.
        val link = "https://songs-1a2b.storage.example/f/${"F".repeat(22)}/0000?X-Amz-Signature=abc"
        val huddle = client(Answer(200, "ok", bodyFails = true), Answer(302, "moved", bodyFails = true), Answer(302, "moved", bodyFails = true), Answer(404, "gone", bodyFails = true))
        assertEquals(200, huddle.put(link, byteArrayOf(1)))
        assertFalse(huddle.createInvite("i".repeat(43), "o".repeat(43)))
        assertEquals("huddle: invites/create redirected, not followed", logged.last())
        assertNull("a range's redirect is read as any answer", huddle.get(link, 0, 1))
        assertNull(huddle.get(link, 0, 1))
        assertEquals(listOf("huddle: bucket GET got no answer (IOException)", "huddle: bucket GET got no answer (IOException)"), logged.takeLast(2))
    }

    @Test
    fun `a part streams with its length, and an API call's body goes buffered`() = runTest {
        // Pinned before A7 (lead): a buffered body is one the connection may send again on a stale connection.
        val huddle = client(Answer(200), Answer(201, """{"expiresAt":1}"""))
        huddle.put("https://songs-1a2b.storage.example/f/${"F".repeat(22)}/0000?X-Amz-Signature=abc", byteArrayOf(1, 2, 3))
        assertTrue(huddle.createInvite("i".repeat(43), "o".repeat(43)))
        assertEquals(3L, opened[0].streamedLength)
        assertEquals(-1L, opened[1].streamedLength)
    }

    @Test
    fun `a 429 that names two Retry-Afters waits the last`() = runTest {
        // Pinned before A7 (lead): HttpURLConnection's getHeaderField(name) is the last value of the name.
        val huddle = client(Answer(429, """{"error":"rate_limited"}""", retryAfter = "120", earlierRetryAfter = "1"), Answer(201, """{"id":"1"}"""))
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        now += 1_000
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals("huddle: messages/send not asked (retry_after, 119 s left)", logged.last())
        assertEquals(1, opened.size)
    }

    @Test
    fun `a 429 whose body fails to read still waits its Retry-After`() = runTest {
        // Pinned before A7 (council r1): the wait is set from the status and headers, before the body is read.
        val huddle = client(Answer(429, """{"error":"rate_limited"}""", retryAfter = "120", bodyFails = true), Answer(201, """{"id":"1"}"""))
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals("huddle: messages/send got no answer (IOException)", logged.last())
        now += 1_000
        assertEquals(PostAnswer.NO_ANSWER, huddle.send(box, Kind.CARD, "ZGF0YQ"))
        assertEquals("huddle: messages/send not asked (retry_after, 119 s left)", logged.last())
        assertEquals(1, opened.size)
    }

    // The port before LrclibClient and MetaClient move onto it (A12b)

    @Test
    fun `the HTTP port disconnects a cancelled exchange at once, so a blocked read ends`() = runTest {
        val stuck = StuckConnection()
        val exchange = launch { UrlConnectionHttp { stuck }.exchange(HttpRequest("GET", "https://$host/x", emptyMap(), null, 1_000, 1_000, 1_024) { true }) }
        runCurrent()
        assertTrue(stuck.reading.await(10, TimeUnit.SECONDS))

        exchange.cancelAndJoin()

        assertFalse(stuck.timedOut)
    }

    @Test
    fun `the HTTP port that keeps connections keeps one whose answer it read to its end, and disconnects every other`() = runTest {
        for (keeps in listOf(true, false)) {
            val queue = mutableListOf(Answer(200, "read"), Answer(200, "past its limit"), Answer(302, "moved"), Answer(200, bodyFails = true), Answer(0, fails = true))
            val connections = mutableListOf<FakeConnection>()
            val http = UrlConnectionHttp(StandardTestDispatcher(testScheduler), keepsConnections = keeps) { uri -> FakeConnection(uri, queue.removeAt(0)).also { connections += it } }

            repeat(5) { http.exchange(HttpRequest("GET", "https://$host/x", emptyMap(), null, 1_000, 1_000, 8) { it == 200 }) }

            assertEquals("$keeps", if (keeps) listOf(0, 1, 1, 1, 1) else listOf(1, 1, 1, 1, 1), connections.map { it.disconnects })
        }
    }

    @Test
    fun `the HTTP port reads no body whose length header is over its limit`() = runTest {
        val small = Answer(200, "small", length = 2_048)
        val http = UrlConnectionHttp(StandardTestDispatcher(testScheduler)) { uri -> FakeConnection(uri, small) }

        val answer = http.exchange(HttpRequest("GET", "https://$host/x", emptyMap(), null, 1_000, 1_000, 1_024) { true }) as HttpAnswer.Answered

        assertEquals(200, answer.status)
        assertNull(answer.body)
    }

    @Test
    fun `the HTTP port tells a timeout, before the status or in the body, from other failures`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(200).headersDelay(2, TimeUnit.SECONDS).build())
            server.enqueue(MockResponse.Builder().code(200).body("late").bodyDelay(2, TimeUnit.SECONDS).build())
            fun ask(url: String = server.url("/x").toString()) = HttpRequest("GET", url, emptyMap(), null, 1_000, 300, 1_024) { true }
            val noStatus = UrlConnectionHttp().exchange(ask()) as HttpAnswer.Failed
            val noBody = UrlConnectionHttp().exchange(ask()) as HttpAnswer.Failed
            val closed = ServerSocket(0).use { it.localPort }
            val refused = UrlConnectionHttp().exchange(ask("http://127.0.0.1:$closed/x")) as HttpAnswer.Failed

            assertEquals(listOf(true to null, true to 200, false to null), listOf(noStatus, noBody, refused).map { it.timedOut to it.status })
        }
    }
}
