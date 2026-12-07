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
            results.forEach { (name, pass) -> println("crypto ${if (pass) "PASS" else "FAIL"} $name") }
            // "read as it is" answers A-1 (a JVM key has no public key in it); it is recorded, not required.
            val failed = results.filter { (name, pass) -> !pass && "as it is" !in name }.map { it.first }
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
