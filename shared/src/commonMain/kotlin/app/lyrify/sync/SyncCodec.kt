package app.lyrify.sync

import app.lyrify.SecureRandom
import okio.ByteString

class SyncItem(val id: ByteArray, val kind: Byte, val keyVersion: Int, val blob: ByteArray, val seq: Long = 0, val writtenAt: Long = 0, val device: ByteArray? = null)

class Plain(val format: Int, val info: ByteArray, val payload: ByteArray)

class SyncHead(val seq: Long, val count: Int, val digest: ByteArray, val device: ByteArray, val at: Long)

class PullPage(val next: Long, val more: Boolean, val items: List<SyncItem>, val head: ByteArray?)

object SyncCodec {
    const val FORMAT: Int = 1
    const val DEVICE: Byte = 0x0b
    const val MAX_PAYLOAD_BYTES: Int = 40 * 1024
    const val ITEM_FRAME_BYTES: Int = 41

    fun info(kind: Byte, record: ByteArray, sub: ByteArray): ByteArray = ByteArray(0)

    fun itemId(keys: SyncKeys, info: ByteArray): ByteArray = ByteArray(16)

    fun aad(id: ByteArray, kind: Byte, keyVersion: Int, device: ByteArray?): ByteArray = ByteArray(0)

    fun plaintext(info: ByteArray, payload: ByteArray): ByteArray = ByteArray(0)

    fun seal(keys: SyncKeys, keyVersion: Int, info: ByteArray, payload: ByteArray, device: ByteArray?, random: SecureRandom): SyncItem = SyncItem(ByteArray(16), 0, keyVersion, ByteArray(0))

    fun open(keys: SyncKeys, item: SyncItem): Plain? = Plain(0, ByteArray(0), ByteArray(0))

    fun pushBody(items: List<SyncItem>, head: ByteArray): ByteArray = ByteArray(0)

    fun readPull(body: ByteArray): PullPage? = PullPage(0, false, emptyList(), null)

    fun readSeqs(body: ByteArray): List<Long>? = emptyList()

    fun sealHead(keys: SyncKeys, keyVersion: Int, head: SyncHead, random: SecureRandom): ByteArray = ByteArray(0)

    fun openHead(keys: SyncKeys, keyVersion: Int, sealed: ByteArray): SyncHead? = SyncHead(0, 0, ByteArray(32), ByteArray(16), 0)

    fun digest(keys: SyncKeys, items: Map<ByteString, ByteString>): ByteArray = ByteArray(32)

    fun sha(blob: ByteArray): ByteString = ByteString.EMPTY
}
