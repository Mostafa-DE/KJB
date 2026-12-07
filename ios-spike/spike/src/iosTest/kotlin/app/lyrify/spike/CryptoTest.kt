package app.lyrify.spike

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/** T-i0-1 on the simulator: every golden set opens with cryptography-kotlin's optimal provider, and bad points are refused. */
class CryptoTest {
    @Test
    fun goldenSetsMatch() = runTest {
        for (set in GOLDEN_SETS) {
            val results = SpikeCrypto.check(set)
            results.forEach { (name, result) -> println("crypto $result $name") }
            val failed = results.filter { it.second == SpikeCrypto.FAIL }.map { it.first }
            assertTrue(failed.isEmpty(), "failed: $failed")
        }
    }

    @Test
    fun sealingOnTheIphoneGivesTheJvmBytes() = runTest {
        val set = JVM_VECTORS
        val sealed = SpikeCrypto.decode(set.sealed)
        val again = SpikeCrypto.seal(SpikeCrypto.decode(set.sealKey), sealed.copyOfRange(1, 13), SpikeCrypto.decode(set.sealPlain), SpikeCrypto.decode(set.sealAad))
        assertContentEquals(sealed, again)
    }
}
