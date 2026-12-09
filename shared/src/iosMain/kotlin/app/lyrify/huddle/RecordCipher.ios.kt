package app.lyrify.huddle

import dev.whyoleg.cryptography.BinarySize.Companion.bits
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES

/** The iPhone's record cipher on cryptography-kotlin's Apple provider, as [HuddleCrypto]'s sealed box uses it. */
actual object RecordCipher {
    // The nonce is the record's index (FileSeal), never random.
    @OptIn(DelicateCryptographyApi::class)
    actual fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray = cipher(key).encryptWithIvBlocking(nonce, plain, aad)

    @OptIn(DelicateCryptographyApi::class)
    actual fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? = try {
        cipher(key).decryptWithIvBlocking(nonce, sealed, aad)
    } catch (_: Exception) {
        null
    }

    private fun cipher(key: ByteArray) =
        CryptographyProvider.Default.get(AES.GCM).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key).cipher(TAG_BITS.bits)

    private const val TAG_BITS = 128
}
