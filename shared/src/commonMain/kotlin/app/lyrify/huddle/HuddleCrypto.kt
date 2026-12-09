package app.lyrify.huddle

import app.lyrify.SecureRandom

/** One side of a P-256 key agreement: the public key as its 65-byte point (0x04, x, y), the private key as PKCS#8. */
class KeyPairBytes(val public: ByteArray, val private: ByteArray)

/**
 * Huddle's cryptography: P-256 key agreement (ECDH), HKDF-SHA256 (RFC 5869), AES-256-GCM with a random 12-byte nonce,
 * PBKDF2-HMAC-SHA256 for the backup's passphrase, and base64url without padding for what travels as text. Each phone's
 * own crypto underneath, the same bytes on both.
 */
expect object HuddleCrypto {
    val PUBLIC_KEY_BYTES: Int
    val KEY_BYTES: Int

    /** A new P-256 key pair: one per invite, and one for each friend an invite is joined from. */
    fun keyPair(random: SecureRandom): KeyPairBytes

    /**
     * The 32-byte secret [private] and the other side's [public] key agree on; null when [public] is not a point of
     * P-256 ([isPublicKey]), so a made-up key never takes part.
     */
    fun agree(private: ByteArray, public: ByteArray): ByteArray?

    /** HKDF-SHA256 (RFC 5869): [length] bytes from [secret], with [salt] (none: 32 zero bytes) and [info]. */
    fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray

    /**
     * [plain] sealed with the 32-byte [key]: its format byte, a fresh 12-byte nonce, then AES-256-GCM's text and tag,
     * which also cover [aad] (the mailbox it goes to, so the server cannot hand it back to its sender) and the format byte.
     */
    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray, random: SecureRandom): ByteArray

    /** What [seal] sealed with [key] and [aad]; null when it was sealed otherwise or changed on the way, by a single bit. */
    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray?

    /** The 32-byte key [passphrase] makes with [salt] over [rounds] of PBKDF2-HMAC-SHA256. */
    fun passphraseKey(passphrase: CharArray, salt: ByteArray, rounds: Int): ByteArray

    /** [bytes] as base64url text without padding: safe in a link, a mailbox id, JSON. */
    fun encode(bytes: ByteArray): String

    /** The bytes of base64url [text]; null when it is not base64url. */
    fun decode(text: String): ByteArray?

    /** Whether [point] is an uncompressed point of P-256: 0x04, then x and y below the field's prime with y² = x³ - 3x + b. */
    fun isPublicKey(point: ByteArray): Boolean
}

/**
 * [HuddleCrypto.isPublicKey] with no BigInteger, for the iPhone, which never leaves the check to its own provider: numbers
 * as eight 32-bit limbs, least significant first. Public data, so it need not run in constant time.
 */
internal object P256Field {
    private const val LIMBS = 8
    private const val MASK = 0xffffffffL
    private val PRIME = limbs(hex("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff"), 0)
    private val B = limbs(hex("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b"), 0)

    fun isPublicKey(point: ByteArray): Boolean {
        if (point.size != 65 || point[0] != 0x04.toByte()) return false
        val x = limbs(point, 1)
        val y = limbs(point, 33)
        if (compare(x, PRIME) >= 0 || compare(y, PRIME) >= 0) return false
        val right = plus(minus(times(times(x, x), x), plus(plus(x, x), x)), B)
        return compare(times(y, y), right) == 0
    }

    /** The 32 big-endian bytes of [bytes] from [from] as limbs. */
    private fun limbs(bytes: ByteArray, from: Int): IntArray = IntArray(LIMBS) { i ->
        val at = from + 28 - 4 * i
        (bytes[at].toInt() and 0xff shl 24) or (bytes[at + 1].toInt() and 0xff shl 16) or (bytes[at + 2].toInt() and 0xff shl 8) or (bytes[at + 3].toInt() and 0xff)
    }

    private fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun compare(a: IntArray, b: IntArray): Int {
        for (i in LIMBS - 1 downTo 0) {
            val order = a[i].toUInt().compareTo(b[i].toUInt())
            if (order != 0) return order
        }
        return 0
    }

    /** [a] + [b] over 256 bits, the carry dropped. */
    private fun add(a: IntArray, b: IntArray): Pair<IntArray, Long> {
        val sum = IntArray(LIMBS)
        var carry = 0L
        for (i in 0 until LIMBS) {
            val s = (a[i].toLong() and MASK) + (b[i].toLong() and MASK) + carry
            sum[i] = s.toInt()
            carry = s ushr 32
        }
        return sum to carry
    }

    /** [a] - [b] over 256 bits, wrapping below zero. */
    private fun subtract(a: IntArray, b: IntArray): IntArray {
        val difference = IntArray(LIMBS)
        var borrow = 0L
        for (i in 0 until LIMBS) {
            val d = (a[i].toLong() and MASK) - (b[i].toLong() and MASK) - borrow
            difference[i] = d.toInt()
            borrow = if (d < 0) 1 else 0
        }
        return difference
    }

    /** ([a] + [b]) mod p, both below p. */
    private fun plus(a: IntArray, b: IntArray): IntArray {
        val (sum, carry) = add(a, b)
        return if (carry != 0L || compare(sum, PRIME) >= 0) subtract(sum, PRIME) else sum
    }

    /** ([a] - [b]) mod p, both below p. */
    private fun minus(a: IntArray, b: IntArray): IntArray = if (compare(a, b) >= 0) subtract(a, b) else add(subtract(a, b), PRIME).first

    /** ([a] × [b]) mod p, both below p: doubled and added over [b]'s bits from the top. */
    private fun times(a: IntArray, b: IntArray): IntArray {
        var product = IntArray(LIMBS)
        for (bit in LIMBS * 32 - 1 downTo 0) {
            product = plus(product, product)
            if (b[bit / 32] ushr (bit % 32) and 1 != 0) product = plus(product, a)
        }
        return product
    }
}
