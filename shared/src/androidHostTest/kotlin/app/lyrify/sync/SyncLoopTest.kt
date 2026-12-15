package app.lyrify.sync

import app.lyrify.huddle.HuddleCrypto
import app.lyrify.reading.DAY_MS
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The loop against the in-memory server (plan 3.3, 3.7): convergence, the 409 rule, paging, retries, refusals, device items. */
@OptIn(ExperimentalCoroutinesApi::class) // testScheduler: virtual time
class SyncLoopTest {
    private val server = FakeSyncServer()
    private val phone: FakeDevice
    private val tablet: FakeDevice

    init {
        wrens(server, 2).let { (phone, tablet) ->
            this.phone = phone
            this.tablet = tablet
        }
    }

    private fun bearer(device: FakeDevice) = "Bearer ${HuddleCrypto.encode(device.token)}"

    private suspend fun converged(order: List<FakeDevice>) {
        phone.edit(bucket(1), "theme", "dark")
        phone.edit(bucket(3), "tabs", "songs")
        server.now += 1_000
        tablet.edit(bucket(1), "theme", "light")
        tablet.edit(bucket(2), "sort", "artist")
        order.forEach { assertEquals(SyncResult.SYNCED, it.sync()) }
        assertEquals(phone.library, tablet.library)
        assertEquals("light", phone.value(bucket(1), "theme"))
        assertEquals("songs", tablet.value(bucket(3), "tabs"))
        assertEquals("artist", phone.value(bucket(2), "sort"))
    }

    @Test
    fun `two devices end equal through push and pull, the newer stamp winning, phone first`() = runTest {
        converged(listOf(phone, tablet, phone))
    }

    @Test
    fun `two devices end equal through push and pull, the newer stamp winning, tablet first`() = runTest {
        converged(listOf(tablet, phone, tablet))
    }

    @Test
    fun `a pull sends the token in its JSON, a push in its header with the seq pulled to, and no answer is read past 1 MiB`() = runTest {
        phone.edit(bucket(1), "theme", "dark")
        assertEquals(SyncResult.SYNCED, phone.sync())
        val pull = server.pulls().single()
        assertEquals("https://sync.example.org/api/v1/sync/pull", pull.url)
        assertEquals("application/json", pull.headers["Content-Type"])
        assertEquals("""{"token":"${HuddleCrypto.encode(phone.token)}","after":0}""", pull.body!!.decodeToString())
        assertNull(pull.headers["Authorization"])
        val push = server.pushes().single()
        assertEquals("https://sync.example.org/api/v1/sync/push", push.url)
        assertEquals(bearer(phone), push.headers["Authorization"])
        assertEquals("0", push.headers["X-Sync-Seq"])
        assertEquals("application/octet-stream", push.headers["Content-Type"])
        assertEquals(listOf(1024 * 1024), listOf(pull, push).map { it.maxBytes }.distinct())
        assertEquals(1, phone.pulledTo)
        assertEquals(1, phone.verified)
    }

    @Test
    fun `a push that meets another device's push first gets 409, and the device pulls and pushes a rebuilt body`() = runTest {
        phone.edit(bucket(1), "theme", "dark")
        tablet.edit(bucket(1), "sort", "artist")
        var raced = false
        server.before = { request ->
            if (!raced && request.url.endsWith("/push") && request.headers["Authorization"] == bearer(phone)) {
                raced = true
                assertEquals(SyncResult.SYNCED, tablet.sync())
            }
            null
        }
        assertEquals(SyncResult.SYNCED, phone.sync())
        val pushes = server.pushes().filter { it.headers["Authorization"] == bearer(phone) }
        assertEquals(listOf("0", "1"), pushes.map { it.headers["X-Sync-Seq"] })
        assertFalse(pushes[0].body!!.contentEquals(pushes[1].body!!))
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals(phone.library, tablet.library)
        assertEquals("artist", phone.value(bucket(1), "sort"))
        assertEquals("dark", tablet.value(bucket(1), "theme"))
    }

    @Test
    fun `a device that meets 409 every round leaves the rest to the next sync`() = runTest {
        phone.edit(bucket(1), "theme", "dark")
        server.before = { request -> if (request.url.endsWith("/push")) FakeSyncServer.answer(409) else null }
        assertEquals(SyncResult.BUSY, phone.sync())
        assertEquals(SyncLoop.ROUNDS, server.pushes().size)
        assertEquals(SyncLoop.ROUNDS, server.pulls().size)
    }

    @Test
    fun `a pull of many pages is written once, after its last page`() = runTest {
        (1..5).forEach { phone.edit(bucket(it), "song", "Harbour Glass $it") }
        assertEquals(SyncResult.SYNCED, phone.sync())
        server.pageItems = 2
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals(listOf(0L, 2L, 4L), server.pulls().drop(1).map(FakeSyncServer::after))
        assertEquals(1, tablet.applies)
        assertEquals(phone.library, tablet.library)
    }

    @Test
    fun `17 changed items go in two pushes, the first of 16`() = runTest {
        (0 until 17).forEach { phone.edit(bucket(it), "song", "Paper Lantern $it") }
        assertEquals(SyncResult.SYNCED, phone.sync())
        val pushes = server.pushes()
        assertEquals(listOf(16, 1), pushes.map { Buffer().write(it.body!!).readInt() })
        assertEquals(listOf("0", "16"), pushes.map { it.headers["X-Sync-Seq"] })
        assertEquals(17, server.seq)
        assertEquals(17, phone.verified)
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals(phone.library, tablet.library)
    }

    @Test
    fun `a 502 is tried once more after 3 s, a bare 503 too, and a 503 with the server's error is not`() = runTest {
        var fails = 1
        server.before = { if (it.url.endsWith("/pull") && fails-- > 0) FakeSyncServer.answer(502, "<html>".encodeToByteArray()) else null }
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(2, server.pulls().size)
        assertEquals(3_000, testScheduler.currentTime)
        fails = 2
        assertEquals(SyncResult.NO_ANSWER, phone.sync())
        assertEquals(4, server.pulls().size)
        server.before = { if (it.url.endsWith("/pull") && fails-- > 0) FakeSyncServer.answer(503) else null }
        fails = 1
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(6, server.pulls().size)
        server.before = { if (it.url.endsWith("/pull")) FakeSyncServer.answer(503, """{"error":"maintenance"}""".encodeToByteArray()) else null }
        val before = testScheduler.currentTime
        assertEquals(SyncResult.NO_ANSWER, phone.sync())
        assertEquals(7, server.pulls().size)
        assertEquals(before, testScheduler.currentTime)
    }

    @Test
    fun `a 429 holds that route back for its Retry-After, and the others go on`() = runTest {
        phone.edit(bucket(1), "theme", "dark")
        var once = true
        server.before = { request ->
            if (once && request.url.endsWith("/push")) {
                once = false
                FakeSyncServer.answer(429, headers = mapOf("retry-after" to "60"))
            } else {
                null
            }
        }
        assertEquals(SyncResult.WAITING, phone.sync())
        server.now += 30_000
        assertEquals(SyncResult.WAITING, phone.sync())
        assertEquals(2, server.pulls().size)
        assertEquals(1, server.pushes().size)
        server.now += 31_000
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(2, server.pushes().size)
    }

    @Test
    fun `401, 410 and 409 on a pull, 413, 507 and 400 on a push end the sync as what they mean`() = runTest {
        listOf(401 to SyncResult.SIGNED_OUT, 410 to SyncResult.RESET, 409 to SyncResult.NO_ANSWER).forEach { (status, result) ->
            server.before = { if (it.url.endsWith("/pull")) FakeSyncServer.answer(status) else null }
            assertEquals(result, phone.sync())
        }
        phone.edit(bucket(1), "theme", "dark")
        listOf(
            Triple(413, "account_full", SyncResult.ACCOUNT_FULL),
            // Past a push limit the batches keep under: not the account's fault, so not "full".
            Triple(413, "too_large", SyncResult.NO_ANSWER),
            Triple(507, "storage_full", SyncResult.SERVER_FULL),
            Triple(400, "bad_request", SyncResult.NO_ANSWER),
        ).forEach { (status, code, result) ->
            server.before = { if (it.url.endsWith("/push")) FakeSyncServer.error(status, code) else null }
            assertEquals(result, phone.sync())
            assertTrue(bucket(1).toByteString() in phone.dirty)
        }
        // The two that are this KJB's bug, not the account's, each say so.
        assertTrue(phone.log.any { "bad_request" in it } && phone.log.any { "too_large" in it })
        server.before = null
        assertEquals(SyncResult.SYNCED, phone.sync())
        // A token the server does not know, signed out elsewhere: the server's own 401.
        tablet.token.fill(0)
        assertEquals(SyncResult.SIGNED_OUT, tablet.sync())
    }

    @Test
    fun `a push refused for another key version ends the sync, without pulling again for it`() = runTest {
        server.keyVersion = 2
        phone.edit(bucket(1), "theme", "dark")
        assertEquals(SyncResult.KEY_CHANGED, phone.sync())
        assertEquals(1, server.pushes().size)
        assertEquals(1, server.pulls().size)
        assertTrue(bucket(1).toByteString() in phone.dirty)
        assertEquals(0, server.seq)
    }

    @Test
    fun `no network is no answer, and nothing is written`() = runTest {
        phone.online = false
        assertEquals(SyncResult.NO_ANSWER, phone.sync())
        assertEquals(0, phone.applies)
    }

    @Test
    fun `a device item opens under the server id of the device that pushed it, and under no other`() = runTest {
        val device = SyncCodec.info(SyncCodec.DEVICE, ByteArray(16), ByteArray(16) { 1 })
        phone.edit(device, "name", "Wren's phone")
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertTrue(server.rows.values.single().device.contentEquals(phone.serverDevice))
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals("Wren's phone", tablet.value(device, "name"))
        server.deviceOf = { tablet.serverDevice }
        val laptop = wrens(server, 3).last()
        assertEquals(SyncResult.PAUSED, laptop.sync())
        assertEquals(0, laptop.applies)
    }

    @Test
    fun `an item of a newer format, or not this KJB's JSON, is kept whole and never merged, while an empty item is not`() = runTest {
        server.stored(bucket(7), SyncCodec.plaintext(bucket(7), """{"a":{"stamp":"1:00000000000000000000000000000001"}}""".encodeToByteArray()).also { it[4] = 2 })
        server.stored(bucket(8), SyncCodec.plaintext(bucket(8), "not json".encodeToByteArray()))
        server.stored(bucket(9), SyncCodec.plaintext(bucket(9), ByteArray(0)))
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals(listOf(2, 1), tablet.opaque.map { it.plain.format })
        tablet.opaque.forEach { assertNull(it.elements) }
        assertTrue(tablet.library.values.all { it.isEmpty() })
    }

    @Test
    fun `a pull gathered past 64 MiB stops with no answer`() = runTest {
        val blob = ByteArray(1024 * 1024 - 200)
        server.before = { request ->
            val seq = FakeSyncServer.after(request) + 1
            FakeSyncServer.answer(
                200,
                Buffer().writeLong(seq).writeByte(if (seq < 80) 1 else 0).writeInt(1)
                    .writeLong(seq).writeLong(seq).writeByte(0x22).writeInt(1).writeLong(seq).writeLong(T0).write(ByteArray(16)).writeInt(blob.size).write(blob).writeInt(0)
                    .readByteArray(),
            )
        }
        assertEquals(SyncResult.NO_ANSWER, phone.sync())
        assertEquals(65, server.pulls().size)
        assertEquals(0, phone.applies)
    }

    @Test
    fun `a page with more set that does not end at its last item pauses`() = runTest {
        server.before = { request ->
            val seq = FakeSyncServer.after(request) + 1
            FakeSyncServer.answer(200, Buffer().writeLong(seq).writeByte(if (seq < 3) 1 else 0).writeInt(0).writeInt(0).readByteArray())
        }
        assertEquals(SyncResult.PAUSED, phone.sync())
        assertEquals(1, server.pulls().size)
    }

    @Test
    fun `an item over 40 KiB with its held elements added back stays here, and the rest is pushed`() = runTest {
        val rook = wrens(server, 3).last()
        assertEquals(SyncResult.SYNCED, rook.sync())
        rook.edit(bucket(1), "ahead", "Harbour Glass ".repeat(200), at = T0 + 2 * DAY_MS)
        assertEquals(SyncResult.SYNCED, rook.sync())
        assertEquals(SyncResult.SYNCED, phone.sync())
        phone.edit(bucket(1), "notes", "x".repeat(39 * 1024))
        phone.edit(bucket(2), "theme", "dark")
        assertEquals(SyncResult.TOO_LARGE, runCatching { phone.sync() }.getOrNull())
        assertTrue(bucket(1).toByteString() in phone.dirty)
        assertFalse(bucket(2).toByteString() in phone.dirty)
    }

    @Test
    fun `two syncs at once on one device run one after the other`() = runTest {
        phone.edit(bucket(1), "theme", "dark")
        var calls = 0
        var most = 0
        server.before = {
            most = maxOf(most, ++calls)
            delay(100)
            calls--
            null
        }
        val both = listOf(async { phone.sync() }, async { phone.sync() }).awaitAll()
        assertEquals(1, most)
        assertEquals(listOf(SyncResult.SYNCED, SyncResult.SYNCED), both)
    }
}
