package app.lyrify.sync

import app.lyrify.huddle.HuddleCrypto
import kotlinx.coroutines.test.runTest
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The head's checks (plan 4.4, R3): a server that leaves an item out, hands back an old blob or an old head, stops paging
 * early or stops keeping heads is caught on a device that synced before, at the end of the pull and before any store write.
 */
class HeadTest {
    private val server = FakeSyncServer()
    private val phone: FakeDevice
    private val tablet: FakeDevice

    init {
        wrens(server, 2).let { (phone, tablet) ->
            this.phone = phone
            this.tablet = tablet
        }
    }

    /** Wren's phone pushes three items and the tablet pulls them: the tablet has verified seq 3. */
    private suspend fun synced() {
        (1..3).forEach { phone.edit(bucket(it), "song", "Paper Lantern $it") }
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals(3, tablet.verified)
    }

    /** The tablet's sync is paused and wrote nothing: no store write, its seqs and copy as they were. */
    private suspend fun refused() {
        val library = tablet.library.mapValues { it.value.toMap() }
        val applies = tablet.applies
        val pulledTo = tablet.pulledTo
        assertEquals(SyncResult.PAUSED, tablet.sync())
        assertEquals(applies, tablet.applies)
        assertEquals(pulledTo, tablet.pulledTo)
        assertEquals(library, tablet.library.mapValues { it.value.toMap() })
    }

    @Test
    fun `an item left out of the pull is caught, and nothing is written`() = runTest {
        synced()
        phone.edit(bucket(4), "song", "Harbour Glass")
        assertEquals(SyncResult.SYNCED, phone.sync())
        server.hidden = { it.seq == 4L }
        refused()
        assertNull(tablet.value(bucket(4), "song"))
        server.hidden = { false }
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals("Harbour Glass", tablet.value(bucket(4), "song"))
    }

    @Test
    fun `an old blob of an item is caught`() = runTest {
        synced()
        phone.edit(bucket(1), "song", "Paper Lantern, live")
        assertEquals(SyncResult.SYNCED, phone.sync())
        server.blobOf = { row -> server.history.first { it.id.contentEquals(row.id) }.blob }
        refused()
        assertEquals("Paper Lantern 1", tablet.value(bucket(1), "song"))
    }

    @Test
    fun `an old head is caught, and so is a head never updated while items advance`() = runTest {
        synced()
        phone.edit(bucket(4), "song", "Harbour Glass")
        assertEquals(SyncResult.SYNCED, phone.sync())
        server.headServed = { server.heads[server.heads.size - 2] }
        refused()
        server.headServed = { server.heads.lastOrNull() }
        server.keepHead = true
        phone.edit(bucket(5), "song", "Kit's mix")
        assertEquals(SyncResult.SYNCED, phone.sync())
        refused()
    }

    @Test
    fun `paging stopped early is caught, also before where the tablet already is`() = runTest {
        synced()
        phone.edit(bucket(4), "song", "Harbour Glass")
        phone.edit(bucket(5), "song", "Kit's mix")
        assertEquals(SyncResult.SYNCED, phone.sync())
        // The current head's seq is past where the pull ended.
        server.endAt = 4
        refused()
        server.endAt = 2
        refused()
    }

    @Test
    fun `a server that stops keeping heads is caught, while a new account with none is fine`() = runTest {
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals(0, tablet.verified)
        synced()
        server.headServed = { null }
        refused()
    }

    @Test
    fun `after its own push the tablet catches the head from before it`() = runTest {
        synced()
        tablet.edit(bucket(6), "song", "Rook's road trip")
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals(4, tablet.verified)
        // The server rewinds to seq 3 with that head, as if the push never landed.
        server.endAt = 3
        server.headServed = { server.heads.first() }
        refused()
    }

    @Test
    fun `a head older than one the tablet verified is caught even when it matches the tablet's copy`() = runTest {
        synced()
        // As when the tablet's rows were put back from before seq 7: only the seq tells that head apart.
        tablet.verified = 7
        refused()
    }

    @Test
    fun `a pull whose next seq runs past a whole head is caught, so no seq is skipped`() = runTest {
        synced()
        phone.edit(bucket(4), "song", "Harbour Glass")
        assertEquals(SyncResult.SYNCED, phone.sync())
        // Every item and the right head, but a next seq past it: the tablet would never ask for seq 5.
        server.endAt = 5
        refused()
    }

    @Test
    fun `a push answer with other seqs than the device expects pauses, and the push is not recorded`() = runTest {
        synced()
        server.seqShift = 1
        phone.edit(bucket(4), "song", "Harbour Glass")
        assertEquals(SyncResult.PAUSED, phone.sync())
        assertEquals(3, phone.pulledTo)
        assertEquals(3, phone.verified)
        assertTrue(bucket(4).toByteString() in phone.dirty)
    }

    @Test
    fun `an old blob sent before the current one is dropped, so a compacted removal never comes back`() = runTest {
        phone.edit(bucket(1), "favourite", "Paper Lantern")
        assertEquals(SyncResult.SYNCED, phone.sync())
        // The favourite was removed long ago and compaction dropped its tombstone: the item is empty now.
        phone.library.getValue(bucket(1).toByteString()).clear()
        phone.dirty += bucket(1).toByteString()
        assertEquals(SyncResult.SYNCED, phone.sync())
        server.replay = { rows -> listOf(server.history.first()) + rows }
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals(listOf(2L), tablet.applied)
        assertNull(tablet.value(bucket(1), "favourite"))
    }

    @Test
    fun `an item pushed again between two pages of a pull is applied once, as its newer copy`() = runTest {
        phone.edit(bucket(1), "song", "Paper Lantern")
        phone.edit(bucket(2), "song", "Harbour Glass")
        assertEquals(SyncResult.SYNCED, phone.sync())
        server.pageItems = 1
        var raced = false
        server.before = { request ->
            if (!raced && request.url.endsWith("/pull") && FakeSyncServer.after(request) == 1L) {
                raced = true
                phone.edit(bucket(1), "song", "Copper Moon")
                assertEquals(SyncResult.SYNCED, phone.sync())
            }
            null
        }
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals(listOf(2L, 3L), tablet.applied)
        assertEquals("Copper Moon", tablet.value(bucket(1), "song"))
        assertEquals(3, tablet.verified)
    }

    @Test
    fun `item seqs that go back within a pull are refused`() = runTest {
        synced()
        phone.edit(bucket(4), "song", "Harbour Glass")
        assertEquals(SyncResult.SYNCED, phone.sync())
        phone.edit(bucket(5), "song", "Kit's mix")
        assertEquals(SyncResult.SYNCED, phone.sync())
        server.replay = { it.reversed() }
        refused()
    }

    @Test
    fun `an item at or below where the tablet pulled to, or past the final next seq, is refused`() = runTest {
        synced()
        phone.edit(bucket(4), "song", "Harbour Glass")
        assertEquals(SyncResult.SYNCED, phone.sync())
        // The current blob of an item the tablet already holds: the copy and the head still match.
        server.replay = { rows -> listOf(server.rows.values.first { it.seq == 1L }) + rows }
        refused()
        server.replay = { rows -> rows.map { FakeSyncServer.Row(it.id, it.kind, it.keyVersion, it.blob, 9, it.writtenAt, it.device) } }
        refused()
    }

    @Test
    fun `old versions whose unkeyed hashes XOR to zero still change the keyed digest`() {
        val random = SecureRandom()
        val n = 300
        val ids = List(n) { ByteArray(16).also(random::nextBytes).toByteString() }
        val before = List(n) { ByteArray(32).also(random::nextBytes).toByteString() }
        val after = List(n) { ByteArray(32).also(random::nextBytes).toByteString() }
        fun unkeyed(id: ByteString, sha: ByteString) = BigInteger(1, MessageDigest.getInstance("SHA-256").digest(id.toByteArray() + sha.toByteArray()))
        // Items whose old and new unkeyed terms differ by XOR zero in all.
        val old = zeroXor(List(n) { unkeyed(ids[it], before[it]).xor(unkeyed(ids[it], after[it])) })
        val current = ids.indices.associate { ids[it] to after[it] }
        val served = ids.indices.associate { ids[it] to if (it in old) before[it] else after[it] }
        val xor = { items: Map<ByteString, ByteString> -> items.entries.fold(BigInteger.ZERO) { sum, (id, sha) -> sum.xor(unkeyed(id, sha)) } }
        assertEquals(xor(current), xor(served))
        assertFalse(SyncCodec.digest(CODE_KEYS, current).contentEquals(SyncCodec.digest(CODE_KEYS, served)))
        assertArrayEquals(SyncCodec.digest(CODE_KEYS, current), SyncCodec.digest(CODE_KEYS, current.entries.reversed().associate { it.toPair() }))
    }

    @Test
    fun `items whose keyed terms XOR to zero, left out, are caught by the head's count`() = runTest {
        // Past 256 items such a set always exists; finding it takes the head key, which this test has and a server has not.
        List(300) { n -> SyncCodec.info(0x22, ByteArray(16).also { it[0] = (n shr 8).toByte(); it[1] = n.toByte() }, byteArrayOf(0)) }
            .forEach { phone.edit(it, "song", "Paper Lantern") }
        assertEquals(SyncResult.SYNCED, phone.sync())
        val rows = server.rows.values.toList()
        val left = zeroXor(rows.map { BigInteger(1, HuddleCrypto.hkdf(CODE_KEYS.head, ByteArray(0), it.id + SyncCodec.sha(it.blob).toByteArray(), 32)) })
        server.hidden = { row -> rows.indexOf(row) in left }
        refused()
    }

    /** The indices of a nonempty set of [vectors] whose XOR is zero, by Gaussian elimination over GF(2). */
    private fun zeroXor(vectors: List<BigInteger>): Set<Int> {
        val rows = ArrayList<Pair<BigInteger, BigInteger>>()
        vectors.forEachIndexed { i, start ->
            var vector = start
            var mask = BigInteger.ONE.shiftLeft(i)
            for ((pivot, pivotMask) in rows) if (vector.testBit(pivot.bitLength() - 1)) {
                vector = vector.xor(pivot)
                mask = mask.xor(pivotMask)
            }
            if (vector.signum() == 0) return vectors.indices.filter(mask::testBit).toSet()
            rows += vector to mask
            rows.sortByDescending { it.first.bitLength() }
        }
        error("no set of ${vectors.size} XORs to zero")
    }
}
