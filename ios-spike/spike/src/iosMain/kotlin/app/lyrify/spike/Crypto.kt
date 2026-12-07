package app.lyrify.spike

import dev.whyoleg.cryptography.BinarySize.Companion.bits
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import dev.whyoleg.cryptography.algorithms.HMAC
import dev.whyoleg.cryptography.algorithms.PBKDF2
import dev.whyoleg.cryptography.algorithms.SHA256
import kotlin.io.encoding.Base64

/**
 * One set of golden vectors (T-i0-1), every byte field base64url without padding, as HuddleCrypto writes them. Made by
 * HuddleCrypto and FileSeal on a JVM ([JVM_VECTORS]) or an Android phone (the spike branch's GoldenVectorsTest), from
 * throwaway test identities Wren and Auk only. The zero set is a pair whose secret starts with a zero byte.
 */
class VectorSet(
    val source: String,
    val wrenPrivate: String,
    val wrenPublic: String,
    val aukPublic: String,
    val secret: String,
    val zeroPrivate: String,
    val zeroOwnPublic: String,
    val zeroPublic: String,
    val zeroSecret: String,
    val hkdfSalt: String,
    val hkdfInfo: String,
    val hkdfOut: String,
    val sealKey: String,
    val sealAad: String,
    val sealPlain: String,
    val sealed: String,
    val passphrase: String,
    val pbkdfSalt: String,
    val pbkdfRounds: Int,
    val pbkdfKey: String,
    val fileKey: String,
    val fileIndex: Int,
    val fileLast: Boolean,
    val filePlain: String,
    val fileSealed: String,
)

/** Every golden set the checks run: the Android phone's joins [JVM_VECTORS] here once made (ios-spike/README.md). */
val GOLDEN_SETS: List<VectorSet> = listOf(JVM_VECTORS)

/**
 * HuddleCrypto's primitives on the iPhone through cryptography-kotlin's optimal provider (CryptoKit first, then
 * CommonCrypto; design.md 5.3), checked against [VectorSet]s. Every call throws on a refusal, so a check reports why.
 */
object SpikeCrypto {
    private val provider = CryptographyProvider.Default
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

    fun decode(text: String): ByteArray = base64.decode(text)

    /** The 32-byte ECDH secret; [ownPublic] is used only when the provider cannot read [private] without it (A-1). */
    suspend fun agree(private: ByteArray, ownPublic: ByteArray, public: ByteArray): ByteArray {
        val ecdh = provider.get(ECDH)
        val peer = ecdh.publicKeyDecoder(EC.Curve.P256).decodeFromByteArray(EC.PublicKey.Format.RAW.Uncompressed, public)
        val decoder = ecdh.privateKeyDecoder(EC.Curve.P256)
        val own = runCatching { decoder.decodeFromByteArray(EC.PrivateKey.Format.DER.Generic, private) }
            .getOrElse { decoder.decodeFromByteArray(EC.PrivateKey.Format.DER.Generic, withPublicKey(private, ownPublic)) }
        return own.sharedSecretGenerator().generateSharedSecretToByteArray(peer)
    }

    /** Whether the provider reads [private] as it is, with no public key added: A-1's question for each source. */
    suspend fun readsAsIs(private: ByteArray): Boolean = runCatching {
        provider.get(ECDH).privateKeyDecoder(EC.Curve.P256).decodeFromByteArray(EC.PrivateKey.Format.DER.Generic, private)
    }.isSuccess

    /** HKDF-SHA256 as HuddleCrypto.hkdf: RFC 5869 over HMAC, an empty salt read as 32 zero bytes. */
    suspend fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val pseudoRandom = hmac(salt.takeIf { it.isNotEmpty() } ?: ByteArray(32), secret)
        var out = ByteArray(0)
        var block = ByteArray(0)
        var counter = 1
        while (out.size < length) {
            block = hmac(pseudoRandom, block + info + counter.toByte())
            out += block
            counter++
        }
        return out.copyOf(length)
    }

    /** HuddleCrypto.open: format byte 1, the 12-byte nonce, then AES-256-GCM text and tag over AAD `1 || aad`. */
    suspend fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray {
        require(sealed[0] == FORMAT) { "format ${sealed[0]}" }
        return gcm(key).decryptWithIv(sealed.copyOfRange(1, 13), sealed.copyOfRange(13, sealed.size), byteArrayOf(FORMAT) + aad)
    }

    /** HuddleCrypto.seal with a given nonce, so a test can seal on the iPhone and open on the JVM's terms. */
    suspend fun seal(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray =
        byteArrayOf(FORMAT) + nonce + gcm(key).encryptWithIv(nonce, plain, byteArrayOf(FORMAT) + aad)

    /** HuddleCrypto.passphraseKey: PBKDF2-HMAC-SHA256, 32 bytes, the passphrase as UTF-8. */
    suspend fun passphraseKey(passphrase: String, salt: ByteArray, rounds: Int): ByteArray =
        provider.get(PBKDF2).secretDerivation(SHA256, rounds, 256.bits, salt).deriveSecretToByteArray(passphrase.encodeToByteArray())

    /** FileSeal.open: nonce `0 (4 bytes) || index (8 bytes)`, AAD `"kjb-file-1" || index (8 bytes) || last`. */
    suspend fun openRecord(key: ByteArray, index: Int, last: Boolean, sealed: ByteArray): ByteArray {
        val nonce = ByteArray(4) + bigEndian(index.toLong())
        val aad = "kjb-file-1".encodeToByteArray() + bigEndian(index.toLong()) + (if (last) 1 else 0).toByte()
        return gcm(key).decryptWithIv(nonce, sealed, aad)
    }

    /**
     * Points every `agree` must refuse (design.md 5.3), made from the valid [point]: a wrong prefix, a wrong length,
     * x at the field's prime, off the curve, and two encodings of an on-curve point KJB never sends.
     */
    fun refusedPoints(point: ByteArray): Map<String, ByteArray> = mapOf(
        "wrong prefix" to byteArrayOf(0x05) + point.copyOfRange(1, 65),
        "64 bytes" to point.copyOf(64),
        "66 bytes" to point + 0.toByte(),
        "x = p" to byteArrayOf(0x04) + P256_PRIME + point.copyOfRange(33, 65),
        "off the curve" to point.copyOf().also { it[64] = (it[64] + 1).toByte() },
        "0x02 prefix, 65 bytes" to byteArrayOf(0x02) + point.copyOfRange(1, 65),
        "compressed, 33 bytes" to byteArrayOf((2 + (point[64].toInt() and 1)).toByte()) + point.copyOfRange(1, 33),
        "infinity" to byteArrayOf(0x00),
    )

    /**
     * Every check of one vector set, line by line with its result (PASS or FAIL), for the app's report and the simulator
     * test's log. A-1's line is a question, not a check: yes or no.
     */
    suspend fun check(set: VectorSet): List<Pair<String, String>> {
        val wrenPrivate = decode(set.wrenPrivate)
        val zeroPrivate = decode(set.zeroPrivate)
        val results = mutableListOf("${set.source}: private key read as it is (A-1)" to if (readsAsIs(wrenPrivate)) "yes" else "no")
        suspend fun line(name: String, block: suspend () -> Boolean) {
            results += name to if (runCatching { block() }.getOrDefault(false)) PASS else FAIL
        }
        line("${set.source}: ECDH") { agree(wrenPrivate, decode(set.wrenPublic), decode(set.aukPublic)).contentEquals(decode(set.secret)) }
        line("${set.source}: ECDH, leading zero byte") {
            val secret = agree(zeroPrivate, decode(set.zeroOwnPublic), decode(set.zeroPublic))
            secret.size == 32 && secret[0] == 0.toByte() && secret.contentEquals(decode(set.zeroSecret))
        }
        line("${set.source}: HKDF") {
            hkdf(decode(set.secret), decode(set.hkdfSalt), decode(set.hkdfInfo), decode(set.hkdfOut).size).contentEquals(decode(set.hkdfOut))
        }
        line("${set.source}: AES-GCM open") { open(decode(set.sealKey), decode(set.sealed), decode(set.sealAad)).contentEquals(decode(set.sealPlain)) }
        line("${set.source}: AES-GCM refuses one flipped bit") {
            val sealed = decode(set.sealed).also { it[20] = (it[20].toInt() xor 1).toByte() }
            runCatching { open(decode(set.sealKey), sealed, decode(set.sealAad)) }.isFailure
        }
        line("${set.source}: PBKDF2") {
            passphraseKey(set.passphrase, decode(set.pbkdfSalt), set.pbkdfRounds).contentEquals(decode(set.pbkdfKey))
        }
        line("${set.source}: song file record") {
            openRecord(decode(set.fileKey), set.fileIndex, set.fileLast, decode(set.fileSealed)).contentEquals(decode(set.filePlain))
        }
        line("${set.source}: song file record refused at another place") {
            runCatching { openRecord(decode(set.fileKey), set.fileIndex + 1, set.fileLast, decode(set.fileSealed)) }.isFailure
        }
        for ((name, point) in refusedPoints(decode(set.aukPublic))) {
            line("${set.source}: refuses $name (A-3)") { runCatching { agree(wrenPrivate, decode(set.wrenPublic), point) }.isFailure }
        }
        return results
    }

    private suspend fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        provider.get(HMAC).keyDecoder(SHA256).decodeFromByteArray(HMAC.Key.Format.RAW, key).signatureGenerator().generateSignature(data)

    private suspend fun gcm(key: ByteArray) = provider.get(AES.GCM).keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, key).cipher()

    /**
     * [pkcs8] rebuilt with [point] as its optional public key (RFC 5915), the one form CommonCrypto reads (F-K6): the
     * 32-byte scalar taken from after `02 01 01 04 20`, put in the fixed P-256 template.
     */
    private fun withPublicKey(pkcs8: ByteArray, point: ByteArray): ByteArray {
        val marker = byteArrayOf(0x02, 0x01, 0x01, 0x04, 0x20)
        val at = (0..pkcs8.size - marker.size).first { i -> marker.indices.all { pkcs8[i + it] == marker[it] } } + marker.size
        return PKCS8_HEAD + pkcs8.copyOfRange(at, at + 32) + PKCS8_PUBLIC + point
    }

    private fun bigEndian(value: Long): ByteArray = ByteArray(8) { (value shr (56 - 8 * it)).toByte() }

    private fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    const val PASS = "PASS"
    const val FAIL = "FAIL"
    private const val FORMAT: Byte = 1
    private val P256_PRIME = hex("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff")
    private val PKCS8_HEAD = hex("308187020100301306072a8648ce3d020106082a8648ce3d030107046d306b0201010420")
    private val PKCS8_PUBLIC = hex("a144034200")
}
