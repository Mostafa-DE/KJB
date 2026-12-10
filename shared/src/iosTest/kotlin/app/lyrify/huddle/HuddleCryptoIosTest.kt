package app.lyrify.huddle

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import kotlin.test.Test

/**
 * A-1's question on the iPhone, as the i0 spike's readsAsIs asked it: does the provider read the JVM's PKCS#8 without its
 * public key? ECDH goes through CryptoKit, which may take the scalar alone, so a green agree does not show that
 * [Pkcs8.withPublicKey] was needed (design 5.3). Logged, never asserted: either answer is fine.
 */
class HuddleCryptoIosTest {
    @Test
    fun `whether the iPhone reads the i0 JVM key as it is is logged`() {
        val readsAsIs = runCatching {
            CryptographyProvider.Default.get(ECDH).privateKeyDecoder(EC.Curve.P256).decodeFromByteArrayBlocking(EC.PrivateKey.Format.DER, HuddleCrypto.decode(HuddleCryptoTest.WREN_PRIVATE)!!)
        }.isSuccess
        println("A-1: the i0 JVM PKCS8 with no public key reads as it is on this iPhone: $readsAsIs")
    }
}
