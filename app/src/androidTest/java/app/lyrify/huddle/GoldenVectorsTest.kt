package app.lyrify.huddle

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom

/**
 * T-i0-1's Android half (lyrify-bench handoff/ios/design.md 4.1, 5.3), on the ios/spike branch only: today's HuddleCrypto
 * and FileSeal on a real phone write one golden set for the iPhone spike, as Kotlin in the spike's VectorSet shape, to
 * this app's files folder (AndroidVectors.kt). Fresh test identities Wren and Auk each run, never a user's key.
 */
@RunWith(AndroidJUnit4::class)
class GoldenVectorsTest {
    private val random = SecureRandom()

    @Test
    fun writesTheAndroidGoldenSet() {
        val wren = HuddleCrypto.keyPair(random)
        val auk = HuddleCrypto.keyPair(random)
        val secret = HuddleCrypto.agree(wren.private, auk.public)!!
        var zero: Pair<KeyPairBytes, KeyPairBytes>
        var zeroSecret: ByteArray
        do {
            zero = HuddleCrypto.keyPair(random) to HuddleCrypto.keyPair(random)
            zeroSecret = HuddleCrypto.agree(zero.first.private, zero.second.public)!!
        } while (zeroSecret[0] != 0.toByte())
        val info = "kjb-huddle-spike".encodeToByteArray()
        val hkdfOut = HuddleCrypto.hkdf(secret, ByteArray(0), info, 64)
        val sealKey = hkdfOut.copyOf(32)
        val aad = "wren-mailbox".encodeToByteArray()
        val plain = "Auk says hi to Wren".encodeToByteArray()
        val sealed = HuddleCrypto.seal(sealKey, plain, aad, random)
        assertArrayEquals(plain, HuddleCrypto.open(sealKey, sealed, aad))
        val passphrase = "wren and auk backup"
        val salt = ByteArray(16).also(random::nextBytes)
        val rounds = 210_000
        val pbkdfKey = HuddleCrypto.passphraseKey(passphrase.toCharArray(), salt, rounds)
        val fileKey = ByteArray(32).also(random::nextBytes)
        val filePlain = ByteArray(1000).also(random::nextBytes)
        val fileSealed = FileSeal.seal(fileKey, 3, true, filePlain)

        val e = HuddleCrypto::encode
        val text = """
            |package app.lyrify.spike
            |
            |// Made by GoldenVectorsTest (ios/spike branch) on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}. Test
            |// identities Wren and Auk, made for this file only; nobody's real key.
            |val ANDROID_VECTORS = VectorSet(
            |    source = "android ${Build.VERSION.SDK_INT}",
            |    wrenPrivate = "${e(wren.private)}",
            |    wrenPublic = "${e(wren.public)}",
            |    aukPublic = "${e(auk.public)}",
            |    secret = "${e(secret)}",
            |    zeroPrivate = "${e(zero.first.private)}",
            |    zeroOwnPublic = "${e(zero.first.public)}",
            |    zeroPublic = "${e(zero.second.public)}",
            |    zeroSecret = "${e(zeroSecret)}",
            |    hkdfSalt = "",
            |    hkdfInfo = "${e(info)}",
            |    hkdfOut = "${e(hkdfOut)}",
            |    sealKey = "${e(sealKey)}",
            |    sealAad = "${e(aad)}",
            |    sealPlain = "${e(plain)}",
            |    sealed = "${e(sealed)}",
            |    passphrase = "$passphrase",
            |    pbkdfSalt = "${e(salt)}",
            |    pbkdfRounds = $rounds,
            |    pbkdfKey = "${e(pbkdfKey)}",
            |    fileKey = "${e(fileKey)}",
            |    fileIndex = 3,
            |    fileLast = true,
            |    filePlain = "${e(filePlain)}",
            |    fileSealed = "${e(fileSealed)}",
            |)
            |""".trimMargin()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.getExternalFilesDir(null), "AndroidVectors.kt").writeText(text)
    }
}
