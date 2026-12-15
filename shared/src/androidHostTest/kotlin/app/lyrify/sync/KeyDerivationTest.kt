package app.lyrify.sync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.SecureRandom

/**
 * The keys a code makes (plan 4.1) and the draft's vectors (draft 5), pinned against Python's hashlib, hmac and
 * cryptography (handoff/sync/y2a.log), so the iPhone can be held to the same bytes.
 */
class KeyDerivationTest {
    private val code = "legal winner thank year wave sausage worth useful"
    private val itemKey = ByteArray(32) { it.toByte() }
    private val info = SyncCodec.info(5, ByteArray(16) { (0xa0 + it).toByte() }, ByteArray(16) { (0xb0 + it).toByte() })
    private val itemId = hex("3e5a1d7b5e34794a9d3068b7b4dd484e")
    private val records = hex("05603417c3e6d6cc896a2f2c08a86c236edf03bb71aff37d6ea2166909ae83df")

    @Test
    fun `the code makes the pinned handle, auth and keys, salt and labels as UTF-8, at 600,000 rounds`() {
        val secrets = SyncAccount.derive(code)!!
        assertArrayEquals(hex("3797fdbab0649e2d15864f4de24df25d"), secrets.handle)
        assertArrayEquals(hex("6387b964d43e9eb6d894e606311f0d4ab4534bbd640eea5b896a2ee557fbd4ca"), secrets.auth)
        assertArrayEquals(records, secrets.keys.records)
        assertArrayEquals(hex("fa1bf35af9a65857220fda40e0c4b5d859b7eb17b2caeee51c60f5903c4c59ca"), secrets.keys.items)
        assertArrayEquals(hex("1105a9e98b77d7f91c30c8fab94b901dc6704d9855ffc916353438bccd605d93"), secrets.keys.head)
    }

    @Test
    fun `each label makes a key of its own, and the code typed otherwise makes the same ones`() {
        val secrets = SyncAccount.derive(code, rounds = 1)!!
        val all = listOf(secrets.handle, secrets.auth, secrets.keys.records, secrets.keys.items, secrets.keys.head)
        assertEquals(5, all.map { it.toList() }.toSet().size)
        assertArrayEquals(secrets.keys.records, SyncAccount.derive(" LEGAL winner  thank year wave sausage worth useful", rounds = 1)!!.keys.records)
    }

    @Test
    fun `the draft's info, item id and AAD vectors`() {
        assertArrayEquals(hex("05a0a1a2a3a4a5a6a7a8a9aaabacadaeafb0b1b2b3b4b5b6b7b8b9babbbcbdbebf"), info)
        assertArrayEquals(itemId, SyncCodec.itemId(SyncKeys(records, itemKey, ByteArray(32)), info))
        assertArrayEquals(hex("3e5a1d7b5e34794a9d3068b7b4dd484e0500000002"), SyncCodec.aad(itemId, 5, 2, null))
    }

    @Test
    fun `the draft's push body vector, then the head`() {
        val body = SyncCodec.pushBody(listOf(SyncItem(itemId, 5, 2, hex("deadbeef"))), hex("c0ffee"))
        assertArrayEquals(hex("00000001" + "3e5a1d7b5e34794a9d3068b7b4dd484e" + "05" + "00000002" + "00000000000000000000000000000000" + "00000004" + "deadbeef"), body.copyOf(49))
        assertArrayEquals(hex("00000003c0ffee"), body.copyOfRange(49, body.size))
    }

    @Test
    fun `the whole sealed box, its format byte in the AAD ahead of the item's`() {
        val nonce = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) = bytes.indices.forEach { bytes[it] = (0xc0 + it).toByte() }
        }
        val payload = """{"a":{"stamp":"1:00000000000000000000000000000000"}}""".encodeToByteArray()
        val item = SyncCodec.seal(SyncKeys(records, itemKey, ByteArray(32)), 2, info, payload, null, nonce)
        assertArrayEquals(itemId, item.id)
        assertEquals(5.toByte(), item.kind)
        assertEquals(2, item.keyVersion)
        assertArrayEquals(
            hex(
                "01c0c1c2c3c4c5c6c7c8c9cacbaddd6a09ec0d9668ef86965636051d46b5fe3763305aa187fe871a3621c70dbd12008c6b6d37c71e108ab299a37a9d9ad5bb" +
                    "506f7ff7631cdd13939b969799b296ea87771f5e31bc1657e7a54c1cfdf42ac0750303c72cea6ac11767653ef3ababf9a34f274671bde4e98cff3ada3ad74b" +
                    "d83da53843ed3f842d90082b4931e64c3c515e2ed5f93b06744f7f262e4637b8a4f9881ee71d2dcc2e897de0cb99c57d1a69ffc2fd69749070067fff7b2655" +
                    "c1b0b67e012c39f683aebb4796d4b68eff1550e953140912dc899cf0fcd220380359d327f4bc11d08e666df2c20e3c6edbefdfb8a6b67cc5aef26bf6f548d5" +
                    "f1ec843315548efb74e303fc377cc03da95cdb6ac16b0137739352c7035516efc7",
            ),
            item.blob,
        )
    }

    private fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
