package app.lyrify.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/** The recovery code (plan 4.1, 4.2): 8 drawn BIP-39 words, 88 bits, typed back however it comes, checked before PBKDF2. */
class RecoveryCodeTest {
    /** A random source that gives [bytes] over and over. */
    private class Fixed(private val bytes: ByteArray) : SecureRandom() {
        override fun nextBytes(out: ByteArray) = out.indices.forEach { out[it] = bytes[it % bytes.size] }
    }

    private val code = "legal winner thank year wave sausage worth useful"

    @Test
    fun `the list is BIP-39's English one, 2,048 sorted words told apart by their first 4 letters`() {
        val words = SyncAccount.WORDS
        assertEquals(2048, words.size)
        assertEquals(words.sorted(), words)
        assertEquals(2048, words.map { it.take(4) }.toSet().size)
        val sha = MessageDigest.getInstance("SHA-256").digest(words.joinToString("\n", postfix = "\n").toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("2f5eed53a4727b4bf8880d8f3f199efc90e58503646d9ff8eff3a2ed3b24dbda", sha)
    }

    @Test
    fun `a code is 8 words of 11 bits each, every one of its 88 bits drawn`() {
        assertEquals("abandon amount liar amount expire adjust cage candy", SyncAccount.draw(Fixed(ByteArray(11) { it.toByte() })))
        assertEquals(List(8) { "zoo" }.joinToString(" "), SyncAccount.draw(Fixed(byteArrayOf(-1))))
        val flipped = (0 until 88).map { bit -> SyncAccount.draw(Fixed(ByteArray(11).also { it[bit / 8] = (0x80 ushr (bit % 8)).toByte() })) }
        assertEquals(89, (flipped + SyncAccount.draw(Fixed(ByteArray(11)))).toSet().size)
    }

    @Test
    fun `a word may repeat, and drawn codes are their own normal form`() {
        val repeated = SyncAccount.draw(Fixed(ByteArray(11)))
        assertEquals(List(8) { "abandon" }.joinToString(" "), repeated)
        assertEquals(repeated, SyncAccount.normalized(repeated))
        val random = SecureRandom()
        val drawn = List(50) { SyncAccount.draw(random) }
        assertEquals(50, drawn.toSet().size)
        drawn.forEach { assertEquals(it, SyncAccount.normalized(it)) }
    }

    @Test
    fun `a typed code is trimmed, its spaces collapsed and its capitals lowered`() {
        assertEquals(code, SyncAccount.normalized("  Legal  WINNER\tthank\nyear wave   sausage worth Useful \n"))
    }

    @Test
    fun `a word's first 4 letters are enough, and any Unicode space parts the words`() {
        assertEquals(code, SyncAccount.normalized("lega winn than year wave saus wort usef"))
        assertEquals(code, SyncAccount.normalized("legal\u00a0winner\u2003thank year wave sausage worth useful"))
        assertEquals("act ${"abandon ".repeat(6)}able", SyncAccount.normalized("act aban aban aban aban aban aban able"))
        assertNull(SyncAccount.normalized("legx winn than year wave saus wort usef"))
        assertNull(SyncAccount.normalized("lega winn than year wav saus wort usef"))
    }

    @Test
    fun `seven or nine words, a word not on the list, or nothing is not a code`() {
        assertNull(SyncAccount.normalized("legal winner thank year wave sausage worth"))
        assertNull(SyncAccount.normalized("$code zoo"))
        assertNull(SyncAccount.normalized("legal winner thank year wave sausage worth usefull"))
        assertNull(SyncAccount.normalized("legal winner thank year wave sausage worth us3ful"))
        assertNull(SyncAccount.normalized(""))
        assertNull(SyncAccount.normalized("   "))
    }

    @Test
    fun `a word not on the list is refused before any PBKDF2 round`() {
        // Zero rounds makes PBKDF2 itself throw, so a null here was decided before it ran.
        assertNull(SyncAccount.derive("legal winner thank year wave sausage worth usefull", rounds = 0))
        assertThrows(IllegalArgumentException::class.java) { SyncAccount.derive(code, rounds = 0) }
        assertNotNull(SyncAccount.derive(code, rounds = 1))
    }

    @Test
    fun `capitals are lowered in the root locale, so a Turkish phone reads the same code`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val typed = "ISLAND LIMIT INFANT IDEA IMAGE INCH INDEX ITEM"
            assertEquals("island limit infant idea image inch index item", SyncAccount.normalized(typed))
            assertTrue(SyncAccount.derive(typed, rounds = 1)!!.handle.contentEquals(SyncAccount.derive(typed.lowercase(Locale.ROOT), rounds = 1)!!.handle))
        } finally {
            Locale.setDefault(before)
        }
    }
}
