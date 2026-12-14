package app.lyrify.sync

import app.lyrify.huddle.HuddleCrypto
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/** Items as they travel (plan 3.5, 3.7): padding buckets, the info inside, the AAD, the empty item, pull and push answers, the head. */
class ItemCodecTest {
    private val random = SecureRandom()
    private val keys = SyncAccount.derive("legal winner thank year wave sausage worth useful", rounds = 1)!!.keys
    private val info = SyncCodec.info(0x22, ByteArray(16), byteArrayOf(4, 0x10, 0, 0, 0))
    private val wren = ByteArray(16) { 1 }
    private val auk = ByteArray(16) { 2 }

    @Test
    fun `a plaintext is padded to the next of 256 B, 1, 4, 16 or 48 KiB, and a payload over 40 KiB is refused`() {
        val header = 6 + info.size
        listOf(0 to 256, 256 - header to 256, 257 - header to 1024, 1024 - header to 1024, 1025 - header to 4096, 4097 - header to 16384, 16385 - header to 49152, 40 * 1024 to 49152).forEach { (payload, bucket) ->
            val plain = SyncCodec.plaintext(info, ByteArray(payload) { 'x'.code.toByte() })
            assertEquals("payload $payload", bucket, plain.size)
            assertEquals("payload $payload", header + payload, Buffer().write(plain, 0, 4).readInt())
            assertTrue(plain.copyOfRange(header + payload, plain.size).all { it == 0.toByte() })
        }
        assertThrows(IllegalArgumentException::class.java) { SyncCodec.plaintext(info, ByteArray(40 * 1024 + 1)) }
    }

    @Test
    fun `an item opens to its format, info and payload, and the info inside gives back its id`() {
        val item = SyncCodec.seal(keys, 1, info, "{}".encodeToByteArray(), null, random)
        val plain = SyncCodec.open(keys, item)!!
        assertEquals(SyncCodec.FORMAT, plain.format)
        assertArrayEquals(info, plain.info)
        assertArrayEquals("{}".encodeToByteArray(), plain.payload)
        assertArrayEquals(item.id, SyncCodec.itemId(keys, plain.info))
        assertEquals(0x22.toByte(), item.kind)
    }

    @Test
    fun `an item whose info inside names another id, or whose framing runs past its content, does not open`() {
        val other = SyncCodec.info(0x22, ByteArray(16), byteArrayOf(4, 0x20, 0, 0, 0))
        val id = SyncCodec.itemId(keys, info)
        fun sealed(plain: ByteArray) = SyncItem(id, 0x22, 1, HuddleCrypto.seal(keys.records, plain, SyncCodec.aad(id, 0x22, 1, null), random))
        assertNotNull(SyncCodec.open(keys, sealed(SyncCodec.plaintext(info, ByteArray(3)))))
        assertNull(SyncCodec.open(keys, sealed(SyncCodec.plaintext(other, ByteArray(3)))))
        val plain = SyncCodec.plaintext(info, ByteArray(3))
        assertNull(SyncCodec.open(keys, sealed(plain.copyOf().also { Buffer().writeInt(257).readByteArray().copyInto(it) })))
        assertNull(SyncCodec.open(keys, sealed(plain.copyOf().also { Buffer().writeInt(5).readByteArray().copyInto(it) })))
        assertNull(SyncCodec.open(keys, sealed(plain.copyOf().also { it[5] = 200.toByte() })))
        assertNull(SyncCodec.open(keys, sealed(ByteArray(5))))
    }

    @Test
    fun `the AAD binds the id, kind and key version, so an item moved or relabelled does not open`() {
        val item = SyncCodec.seal(keys, 1, info, "{}".encodeToByteArray(), null, random)
        val elsewhere = SyncCodec.itemId(keys, SyncCodec.info(0x22, ByteArray(16), byteArrayOf(4, 0x30, 0, 0, 0)))
        assertNull(SyncCodec.open(keys, SyncItem(elsewhere, item.kind, 1, item.blob)))
        assertNull(SyncCodec.open(keys, SyncItem(item.id, 0x23, 1, item.blob)))
        assertNull(SyncCodec.open(keys, SyncItem(item.id, item.kind, 2, item.blob)))
        assertNull(SyncCodec.open(SyncAccount.derive("legal winner thank year wave sausage worth zoo", rounds = 1)!!.keys, item))
    }

    @Test
    fun `a device item opens only with the server id of the device that pushed it`() {
        val device = SyncCodec.info(SyncCodec.DEVICE, ByteArray(16), ByteArray(16) { 7 })
        val item = SyncCodec.seal(keys, 1, device, """{"name":{"value":"Wren's phone"}}""".encodeToByteArray(), wren, random)
        assertNotNull(SyncCodec.open(keys, SyncItem(item.id, item.kind, 1, item.blob, device = wren)))
        assertNull(SyncCodec.open(keys, SyncItem(item.id, item.kind, 1, item.blob, device = auk)))
        assertNull(SyncCodec.open(keys, SyncItem(item.id, item.kind, 1, item.blob)))
        // Another kind never binds a device id, whichever the pull names.
        val plain = SyncCodec.seal(keys, 1, info, "{}".encodeToByteArray(), wren, random)
        assertNotNull(SyncCodec.open(keys, SyncItem(plain.id, plain.kind, 1, plain.blob, device = auk)))
    }

    @Test
    fun `the empty item is the same 256 bytes on two devices`() {
        val phone = SyncCodec.seal(keys, 1, info, ByteArray(0), null, SecureRandom())
        val tablet = SyncCodec.seal(keys, 1, info, ByteArray(0), null, SecureRandom())
        assertFalse(phone.blob.contentEquals(tablet.blob))
        val aad = SyncCodec.aad(phone.id, phone.kind, 1, null)
        val one = HuddleCrypto.open(keys.records, phone.blob, aad)!!
        assertArrayEquals(one, HuddleCrypto.open(keys.records, tablet.blob, aad))
        assertEquals(256, one.size)
        assertEquals(6 + info.size, Buffer().write(one, 0, 4).readInt())
        assertEquals(0, SyncCodec.open(keys, phone)!!.payload.size)
    }

    @Test
    fun `a pull page reads back every field, and a device id only on a device item`() {
        val page = Buffer().writeLong(9).writeByte(1).writeInt(2)
            .write(ByteArray(16) { 3 }).writeByte(0x22).writeInt(1).writeLong(8).writeLong(1_700_000_000_123).write(wren).writeInt(3).write(byteArrayOf(1, 2, 3))
            .write(ByteArray(16) { 4 }).writeByte(SyncCodec.DEVICE.toInt()).writeInt(1).writeLong(9).writeLong(1_700_000_000_456).write(auk).writeInt(1).write(byteArrayOf(9))
            .writeInt(2).write(byteArrayOf(7, 7)).readByteArray()
        val read = SyncCodec.readPull(page)!!
        assertEquals(9, read.next)
        assertTrue(read.more)
        assertEquals(listOf(8L, 9L), read.items.map { it.seq })
        assertEquals(listOf(1_700_000_000_123, 1_700_000_000_456), read.items.map { it.writtenAt })
        assertNull(read.items[0].device)
        assertArrayEquals(auk, read.items[1].device)
        assertArrayEquals(byteArrayOf(1, 2, 3), read.items[0].blob)
        assertArrayEquals(byteArrayOf(7, 7), read.head)
        assertNull(SyncCodec.readPull(page.copyOf(page.size - 1)))
        assertNull(SyncCodec.readPull(page + 0))
        assertNull(SyncCodec.readPull(Buffer().writeLong(0).writeByte(0).writeInt(-1).writeInt(0).readByteArray()))
        assertNull(SyncCodec.readPull(Buffer().writeLong(0).writeByte(0).writeInt(0).writeInt(-1).readByteArray()))
        assertNull(SyncCodec.readPull(Buffer().writeLong(0).writeByte(0).writeInt(0).writeInt(0).readByteArray())!!.head)
    }

    @Test
    fun `a push answer reads back the seqs, and nothing else`() {
        val answer = Buffer().writeInt(2).writeLong(5).writeLong(6).readByteArray()
        assertEquals(listOf(5L, 6L), SyncCodec.readSeqs(answer))
        assertNull(SyncCodec.readSeqs(answer.copyOf(answer.size - 1)))
        assertNull(SyncCodec.readSeqs(answer + 0))
    }

    @Test
    fun `a head opens only under its account's records key and key version`() {
        val head = SyncHead(42, 3, ByteArray(32) { 5 }, wren, 1_700_000_000_000)
        val sealed = SyncCodec.sealHead(keys, 1, head, random)
        val read = SyncCodec.openHead(keys, 1, sealed)!!
        assertEquals(42, read.seq)
        assertEquals(3, read.count)
        assertArrayEquals(head.digest, read.digest)
        assertArrayEquals(wren, read.device)
        assertEquals(1_700_000_000_000, read.at)
        assertNull(SyncCodec.openHead(keys, 2, sealed))
        assertNull(SyncCodec.openHead(SyncAccount.derive("legal winner thank year wave sausage worth zoo", rounds = 1)!!.keys, 1, sealed))
        // An item sealed under the same key is not a head.
        assertNull(SyncCodec.openHead(keys, 1, SyncCodec.seal(keys, 1, info, ByteArray(0), null, random).blob))
    }
}
