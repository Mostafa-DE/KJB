package app.lyrify.huddle

import app.lyrify.SecureRandom
import dev.whyoleg.cryptography.BinarySize.Companion.bits
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import dev.whyoleg.cryptography.algorithms.HMAC
import dev.whyoleg.cryptography.algorithms.PBKDF2
import dev.whyoleg.cryptography.algorithms.SHA256
import kotlin.io.encoding.Base64

/**
 * The iPhone's Huddle cryptography (design 5.3) on cryptography-kotlin's Apple provider, byte for byte as the Android
 * actual: the public key a 65-byte point, the private key PKCS#8, the same HKDF loop, the same sealed box. The curve check
 * is [P256Field]'s, never the provider's. Keys come from the provider's own random source.
 */
actual object HuddleCrypto {
    actual val PUBLIC_KEY_BYTES: Int = 65
    actual val KEY_BYTES: Int = 32

    private val provider = CryptographyProvider.Default
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

    actual fun keyPair(random: SecureRandom): KeyPairBytes {
        val pair = provider.get(ECDH).keyPairGenerator(EC.Curve.P256).generateKeyBlocking()
        return KeyPairBytes(pair.publicKey.encodeToByteArrayBlocking(EC.PublicKey.Format.RAW), pair.privateKey.encodeToByteArrayBlocking(EC.PrivateKey.Format.DER))
    }

    actual fun agree(own: KeyPairBytes, public: ByteArray): ByteArray? {
        if (!isPublicKey(public)) return null
        // A JVM-made PKCS#8 leaves out its public key; Apple's SecKey path needs it, CryptoKit's ECDH may not (design 5.3, A-1).
        val private = Pkcs8.withPublicKey(own.private, own.public) ?: own.private
        return try {
            val ecdh = provider.get(ECDH)
            val key = ecdh.privateKeyDecoder(EC.Curve.P256).decodeFromByteArrayBlocking(EC.PrivateKey.Format.DER, private)
            val other = ecdh.publicKeyDecoder(EC.Curve.P256).decodeFromByteArrayBlocking(EC.PublicKey.Format.RAW, public)
            key.sharedSecretGenerator().generateSharedSecretToByteArrayBlocking(other)
        } catch (_: Exception) {
            null
        }
    }

    actual fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..MAX_HKDF_BYTES) { "HKDF of $length bytes" }
        val pseudoRandom = hmac(salt.takeIf { it.isNotEmpty() } ?: ByteArray(HASH_BYTES), secret)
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

    // The nonce is chosen here, as the Android actual does, so the box keeps its layout.
    @OptIn(DelicateCryptographyApi::class)
    actual fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray, random: SecureRandom): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        return byteArrayOf(FORMAT) + nonce + cipher(key).encryptWithIvBlocking(nonce, plain, byteArrayOf(FORMAT) + aad)
    }

    @OptIn(DelicateCryptographyApi::class)
    actual fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray? {
        if (sealed.size < HEADER_BYTES + TAG_BITS / Byte.SIZE_BITS || sealed[0] != FORMAT) return null
        return try {
            cipher(key).decryptWithIvBlocking(sealed.copyOfRange(1, HEADER_BYTES), sealed.copyOfRange(HEADER_BYTES, sealed.size), byteArrayOf(FORMAT) + aad)
        } catch (_: Exception) {
            null
        }
    }

    actual fun passphraseKey(passphrase: CharArray, salt: ByteArray, rounds: Int): ByteArray {
        // UTF-8, as the JDK's PBKDF2WithHmacSHA256 reads a passphrase.
        val bytes = passphrase.concatToString().encodeToByteArray()
        return try {
            provider.get(PBKDF2).secretDerivation(SHA256, rounds, (KEY_BYTES * Byte.SIZE_BITS).bits, salt).deriveSecretToByteArrayBlocking(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    actual fun encode(bytes: ByteArray): String = base64.encode(bytes)

    actual fun decode(text: String): ByteArray? = try {
        base64.decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }

    actual fun isPublicKey(point: ByteArray): Boolean = P256Field.isPublicKey(point)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        provider.get(HMAC).keyDecoder(SHA256).decodeFromByteArrayBlocking(HMAC.Key.Format.RAW, key).signatureGenerator().generateSignatureBlocking(data)

    private fun cipher(key: ByteArray) =
        provider.get(AES.GCM).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key).cipher(TAG_BITS.bits)

    private const val HASH_BYTES = 32
    private const val MAX_HKDF_BYTES = 255 * HASH_BYTES

    /** The sealed box's format, its first byte. */
    private const val FORMAT: Byte = 1
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val HEADER_BYTES = 1 + NONCE_BYTES
}
