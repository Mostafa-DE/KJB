package app.lyrify.huddle

import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

actual object RecordCipher {
    actual fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray = cipher(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(plain)

    actual fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? = try {
        cipher(Cipher.DECRYPT_MODE, key, nonce, aad).doFinal(sealed)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray): Cipher = Cipher.getInstance(AES_GCM).apply {
        init(mode, SecretKeySpec(key, AES), GCMParameterSpec(TAG_BITS, nonce))
        updateAAD(aad)
    }

    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val AES = "AES"
    private const val TAG_BITS = 128
}
