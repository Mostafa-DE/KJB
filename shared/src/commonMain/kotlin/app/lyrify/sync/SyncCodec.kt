package app.lyrify.sync

import app.lyrify.SecureRandom
import app.lyrify.huddle.HuddleCrypto
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import okio.EOFException

// Items, bodies and the head as they travel (lyrify-bench handoff/sync/plan.md 3.5, 3.7 and 4.4, the draft's section 5):
// every integer big-endian.

/**
 * One item as the server holds it (3.5, 3.7): its keyed [id], its [kind] and [keyVersion] in clear, and the sealed [blob].
 * From a pull or a push answer also its [seq]; from a pull the server's write time [writtenAt] (R20) and, for a device
 * item, the server id of the device that pushed it ([device], R9).
 */
class SyncItem(val id: ByteArray, val kind: Byte, val keyVersion: Int, val blob: ByteArray, val seq: Long = 0, val writtenAt: Long = 0, val device: ByteArray? = null)

/** An item's plaintext once opened (3.5): its item [format], the [info] its id was made from, and its [payload]. */
class Plain(val format: Int, val info: ByteArray, val payload: ByteArray)

/** The account's head (4.4): its [seq] and [count] of items after a push, their [digest], the pushing device's server id ([device]) and when ([at]). */
class SyncHead(val seq: Long, val count: Int, val digest: ByteArray, val device: ByteArray, val at: Long)

/** One page of a pull answer (3.7): the [next] seq, whether there is [more], its [items], and the sealed [head] (null before the first push). */
class PullPage(val next: Long, val more: Boolean, val items: List<SyncItem>, val head: ByteArray?)

object SyncCodec {
    /** The item format this KJB writes; an item of another is kept whole, never merged (3.4 `opaque`). */
    const val FORMAT: Int = 1

    /** The `device` kind, whose AAD also binds the pushing device's server id (R9). */
    const val DEVICE: Byte = 0x0b

    /** A payload at most, so a sealed item stays in the 48 KiB bucket (R7). */
    const val MAX_PAYLOAD_BYTES: Int = 40 * 1024

    /** `info` = kind (1) ‖ record id (16) ‖ sub; the item's id is keyed, so the server never learns the record (3.5). */
    fun info(kind: Byte, record: ByteArray, sub: ByteArray): ByteArray = byteArrayOf(kind) + record + sub

    fun itemId(keys: SyncKeys, info: ByteArray): ByteArray = HuddleCrypto.hkdf(keys.items, ByteArray(0), info, ID_BYTES)

    /** `item_id ‖ kind ‖ key_version`, and for a device item its server device id too (R9). */
    fun aad(id: ByteArray, kind: Byte, keyVersion: Int, device: ByteArray?): ByteArray =
        Buffer().write(id).writeByte(kind.toInt()).writeInt(keyVersion).apply { if (kind == DEVICE) write(device ?: ByteArray(0)) }.readByteArray()

    /**
     * Content length (4) ‖ item format (1) ‖ info length (1) ‖ [info] ‖ [payload], zeros to the next of 256 B, 1, 4, 16 or
     * 48 KiB, so a size never tells what is inside. An empty payload is the empty item, the same bytes on every device.
     */
    fun plaintext(info: ByteArray, payload: ByteArray): ByteArray {
        require(payload.size <= MAX_PAYLOAD_BYTES && info.size <= MAX_INFO_BYTES) { "payload of ${payload.size} B, info of ${info.size} B" }
        val content = HEADER_BYTES + info.size + payload.size
        return Buffer().writeInt(content).writeByte(FORMAT).writeByte(info.size).write(info).write(payload).readByteArray().copyOf(BUCKETS.first { it >= content })
    }

    /** [payload] sealed as the item made from [info]; [device] is this device's server id, bound into a device item. */
    fun seal(keys: SyncKeys, keyVersion: Int, info: ByteArray, payload: ByteArray, device: ByteArray?, random: SecureRandom): SyncItem {
        val id = itemId(keys, info)
        return SyncItem(id, info[0], keyVersion, HuddleCrypto.seal(keys.records, plaintext(info, payload), aad(id, info[0], keyVersion, device), random))
    }

    /** [item]'s plaintext; null when it does not open, its framing is wrong, or the info inside does not give back its id. */
    fun open(keys: SyncKeys, item: SyncItem): Plain? {
        val plain = HuddleCrypto.open(keys.records, item.blob, aad(item.id, item.kind, item.keyVersion, item.device)) ?: return null
        if (plain.size < HEADER_BYTES) return null
        val content = Buffer().write(plain, 0, 4).readInt()
        val infoEnd = HEADER_BYTES + (plain[5].toInt() and 0xff)
        if (content !in infoEnd..plain.size) return null
        val info = plain.copyOfRange(HEADER_BYTES, infoEnd)
        if (info.firstOrNull() != item.kind || !itemId(keys, info).contentEquals(item.id)) return null
        return Plain(plain[4].toInt() and 0xff, info, plain.copyOfRange(infoEnd, content))
    }

    /** A push (draft 5): count (4), each item as id ‖ kind ‖ key_version ‖ replaces (16 zero bytes until v2's rotation) ‖ length (4) ‖ blob, then the head as length (4) ‖ sealed. */
    fun pushBody(items: List<SyncItem>, head: ByteArray): ByteArray = Buffer().apply {
        writeInt(items.size)
        items.forEach { writeItem(it).writeInt(it.blob.size).write(it.blob) }
        writeInt(head.size).write(head)
    }.readByteArray()

    /**
     * A pull answer's page (3.7): the next seq (8), more (1), count (4), each item as id ‖ kind ‖ key_version ‖ seq (8) ‖
     * write time (8, ms) ‖ server device id (16, zeros but for a device item) ‖ length (4) ‖ blob, then the head as length
     * (4) ‖ sealed, none when 0. Null when it is not one.
     */
    fun readPull(body: ByteArray): PullPage? = read(body) {
        val next = readLong()
        val more = readByte().toInt() != 0
        val items = buildList {
            repeat(readInt().also { require(it >= 0) }) {
                val id = readByteArray(ID_BYTES.toLong())
                val kind = readByte()
                val keyVersion = readInt()
                val seq = readLong()
                val writtenAt = readLong()
                val device = readByteArray(ID_BYTES.toLong()).takeIf { kind == DEVICE }
                add(SyncItem(id, kind, keyVersion, readByteArray(readInt().toLong()), seq, writtenAt, device))
            }
        }
        PullPage(next, more, items, readByteArray(readInt().toLong()).takeIf { it.isNotEmpty() })
    }

    /** [head] sealed under the records key, its AAD the UTF-8 of "kjb-shelf-head" ‖ key_version (draft 5). */
    fun sealHead(keys: SyncKeys, keyVersion: Int, head: SyncHead, random: SecureRandom): ByteArray =
        HuddleCrypto.seal(keys.records, Buffer().writeLong(head.seq).writeInt(head.count).write(head.digest).write(head.device).writeLong(head.at).readByteArray(), headAad(keyVersion), random)

    fun openHead(keys: SyncKeys, keyVersion: Int, sealed: ByteArray): SyncHead? {
        val plain = HuddleCrypto.open(keys.records, sealed, headAad(keyVersion))?.takeIf { it.size == HEAD_BYTES } ?: return null
        return Buffer().write(plain).run { SyncHead(readLong(), readInt(), readByteArray(DIGEST_BYTES.toLong()), readByteArray(ID_BYTES.toLong()), readLong()) }
    }

    /** The XOR over [items] (item id to its blob's SHA-256) of `hkdf(headKey, item_id ‖ SHA-256(blob))`: keyed, so the server cannot balance an old blob against others (4.4). */
    fun digest(keys: SyncKeys, items: Map<ByteString, ByteString>): ByteArray = items.entries.fold(ByteArray(DIGEST_BYTES)) { sum, (id, sha) ->
        val term = HuddleCrypto.hkdf(keys.head, ByteArray(0), id.toByteArray() + sha.toByteArray(), DIGEST_BYTES)
        ByteArray(DIGEST_BYTES) { (sum[it].toInt() xor term[it].toInt()).toByte() }
    }

    fun sha(blob: ByteArray): ByteString = blob.toByteString().sha256()

    private fun Buffer.writeItem(item: SyncItem): Buffer = write(item.id).writeByte(item.kind.toInt()).writeInt(item.keyVersion).write(ByteArray(ID_BYTES))

    private fun headAad(keyVersion: Int): ByteArray = Buffer().writeUtf8(HEAD_AAD).writeInt(keyVersion).readByteArray()

    /** [body] read by [reading] to its last byte; null when it ends early, has bytes left over or gives a negative length. */
    private fun <T> read(body: ByteArray, reading: Buffer.() -> T): T? = try {
        Buffer().write(body).run { reading().takeIf { exhausted() } }
    } catch (_: EOFException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private const val ID_BYTES = 16

    /** Bytes [pushBody] frames each item with: id, kind, key_version, replaces and length. */
    const val ITEM_FRAME_BYTES: Int = ID_BYTES + 1 + 4 + ID_BYTES + 4

    private const val DIGEST_BYTES = 32
    private const val HEADER_BYTES = 6
    private const val MAX_INFO_BYTES = 255
    private const val HEAD_BYTES = 8 + 4 + DIGEST_BYTES + ID_BYTES + 8
    private const val HEAD_AAD = "kjb-shelf-head"
    private val BUCKETS = intArrayOf(256, 1024, 4 * 1024, 16 * 1024, 48 * 1024)
}
