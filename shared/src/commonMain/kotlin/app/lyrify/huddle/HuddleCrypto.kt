package app.lyrify.huddle

import app.lyrify.SecureRandom

/** One side of a P-256 key agreement: the public key as its 65-byte point (0x04, x, y), the private key as PKCS#8. */
class KeyPairBytes(val public: ByteArray, val private: ByteArray)

/**
 * Huddle's cryptography: P-256 key agreement (ECDH), HKDF-SHA256 (RFC 5869), AES-256-GCM with a random 12-byte nonce,
 * PBKDF2-HMAC-SHA256 for the backup's passphrase, and base64url without padding for what travels as text. Each phone's
 * own crypto underneath, the same bytes on both. Nonces come from the caller's [SecureRandom], and so do key pairs on
 * Android; the iPhone's provider makes key pairs from its own random source.
 */
expect object HuddleCrypto {
    val PUBLIC_KEY_BYTES: Int
    val KEY_BYTES: Int

    fun keyPair(random: SecureRandom): KeyPairBytes

    /** The secret [own]'s private key and [public] agree on, null when [public] is off P-256; the iPhone also reads [own]'s point, to complete a PKCS#8 that lacks it. */
    fun agree(own: KeyPairBytes, public: ByteArray): ByteArray?

    fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray

    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray, random: SecureRandom): ByteArray

    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray?

    /** The 32-byte key [passphrase] makes with [salt] over [rounds] of PBKDF2-HMAC-SHA256. */
    fun passphraseKey(passphrase: CharArray, salt: ByteArray, rounds: Int): ByteArray

    fun encode(bytes: ByteArray): String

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

    /** [text]'s bytes, two hex digits each. */
    fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** The 32 big-endian bytes of [bytes] from [from] as limbs. */
    private fun limbs(bytes: ByteArray, from: Int): IntArray = IntArray(LIMBS) { i ->
        val at = from + 28 - 4 * i
        (bytes[at].toInt() and 0xff shl 24) or (bytes[at + 1].toInt() and 0xff shl 16) or (bytes[at + 2].toInt() and 0xff shl 8) or (bytes[at + 3].toInt() and 0xff)
    }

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

/**
 * A P-256 PKCS#8 private key with its public point added (RFC 5915's optional `[1]`): the JVM's SunEC leaves it out, and
 * Apple's SecKey path needs it; CryptoKit, which does ECDH here, may read the scalar alone (design 5.3, A-1). Plain DER
 * walking, no provider, so the JVM tests it as the iPhone runs it.
 */
internal object Pkcs8 {
    private const val SEQUENCE = 0x30
    private const val OCTET_STRING = 0x04
    private const val BIT_STRING = 0x03
    private const val CURVE = 0xa0
    private const val PUBLIC_KEY = 0xa1
    private val VERSION = byteArrayOf(0x02, 0x01, 0x00)
    private val EC_VERSION = byteArrayOf(0x02, 0x01, 0x01)
    private val SCALAR = byteArrayOf(OCTET_STRING.toByte(), 32)

    /** id-ecPublicKey with prime256v1. */
    private val ALGORITHM = P256Field.hex("301306072a8648ce3d020106082a8648ce3d030107")

    /** RFC 5915's optional curve field, taken only as prime256v1. */
    private val P256 = P256Field.hex("a00a06082a8648ce3d030107")

    /**
     * [pkcs8] with [point] as its public key: the same bytes when it has one already, null when [pkcs8] is not a P-256
     * PKCS#8 or [point] not a point of P-256. Whether [point] is this key's own is not checked: it is the one stored with it.
     */
    fun withPublicKey(pkcs8: ByteArray, point: ByteArray): ByteArray? {
        if (!P256Field.isPublicKey(point)) return null
        val info = inside(elements(pkcs8)?.singleOrNull(), SEQUENCE) ?: return null
        // No attributes: no phone writes them, and without them every field kept has one size.
        if (info.size != 3 || !info[0].contentEquals(VERSION) || !info[1].contentEquals(ALGORITHM)) return null
        val key = inside(inside(info[2], OCTET_STRING)?.singleOrNull(), SEQUENCE) ?: return null
        if (key.size < 2 || !key[0].contentEquals(EC_VERSION) || !key[1].copyOf(2).contentEquals(SCALAR)) return null
        val optional = key.drop(2).map { it[0].toInt() and 0xff }
        if (optional != listOf(CURVE, PUBLIC_KEY).filter { it in optional }) return null
        if (key.drop(2).any { it[0] == CURVE.toByte() && !it.contentEquals(P256) }) return null
        if (PUBLIC_KEY in optional) return pkcs8
        val spliced = der(SEQUENCE, (key + der(PUBLIC_KEY, der(BIT_STRING, byteArrayOf(0) + point))).reduce(ByteArray::plus))
        return der(SEQUENCE, info[0] + info[1] + der(OCTET_STRING, spliced))
    }

    /** The DER elements [bytes] holds one after another, each whole; null when they do not parse. */
    private fun elements(bytes: ByteArray): List<ByteArray>? {
        val found = mutableListOf<ByteArray>()
        var at = 0
        while (at < bytes.size) {
            if (at + 2 > bytes.size) return null
            val first = bytes[at + 1].toInt() and 0xff
            val lengthBytes = if (first < 0x80) 0 else first - 0x80
            if (first == 0x80 || lengthBytes > 2 || at + 2 + lengthBytes > bytes.size) return null
            val length = if (lengthBytes == 0) first else (0 until lengthBytes).fold(0) { n, i -> n shl 8 or (bytes[at + 2 + i].toInt() and 0xff) }
            val end = at + 2 + lengthBytes + length
            if (end > bytes.size) return null
            found += bytes.copyOfRange(at, end)
            at = end
        }
        return found
    }

    /** The elements inside [element] when it is one with [tag]. */
    private fun inside(element: ByteArray?, tag: Int): List<ByteArray>? {
        if (element == null || element[0] != tag.toByte()) return null
        val first = element[1].toInt() and 0xff
        return elements(element.copyOfRange(if (first < 0x80) 2 else 2 + first - 0x80, element.size))
    }

    /** [contents] under [tag]; at most 147 bytes here, so one length byte is enough. */
    private fun der(tag: Int, contents: ByteArray): ByteArray =
        byteArrayOf(tag.toByte()) + (if (contents.size < 0x80) byteArrayOf(contents.size.toByte()) else byteArrayOf(0x81.toByte(), contents.size.toByte())) + contents
}
