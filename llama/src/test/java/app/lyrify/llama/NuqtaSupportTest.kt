package app.lyrify.llama

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Design D, "Who can run Nuqta": [Nuqta.supported] reads /proc/self/auxv's pairs of 64-bit little-endian words (type,
 * then value) up to the type-0 AT_NULL pair, and is true only when AT_HWCAP (16) has HWCAP_ASIMDDP (bit 20), the dotprod
 * instructions libnuqta.so is built for. Anything it cannot read is false. It never loads libnuqta.so.
 */
class NuqtaSupportTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun auxv(vararg pairs: Pair<Long, Long>, tail: ByteArray = ByteArray(0)): File {
        val words = ByteBuffer.allocate(pairs.size * 16).order(ByteOrder.LITTLE_ENDIAN)
        pairs.forEach { (type, value) -> words.putLong(type).putLong(value) }
        return folder.newFile().apply { writeBytes(words.array() + tail) }
    }

    private val dotprod = 1L shl 20

    @Test
    fun `a CPU whose AT_HWCAP has the dotprod bit can run Nuqta`() {
        assertTrue(Nuqta.supported(auxv(33L to 0x7fff0000L, 16L to (0x8fffL or dotprod), 6L to 4096L, 0L to 0L)))
    }

    @Test
    fun `a CPU without the dotprod bit cannot, whatever its other bits`() {
        assertFalse(Nuqta.supported(auxv(16L to (dotprod - 1), 26L to dotprod, 0L to 0L)))
        assertFalse(Nuqta.supported(auxv(16L to (1L shl 21), 0L to 0L)))
    }

    @Test
    fun `the words are little-endian`() {
        val big = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN).putLong(16L).putLong(dotprod).putLong(0L).putLong(0L)
        assertFalse(Nuqta.supported(folder.newFile().apply { writeBytes(big.array()) }))
    }

    @Test
    fun `the pairs end at AT_NULL, so a pair after it is not read`() {
        assertFalse(Nuqta.supported(auxv(6L to 4096L, 0L to 0L, 16L to dotprod)))
    }

    @Test
    fun `an empty, cut short or missing file is no`() {
        assertFalse(Nuqta.supported(auxv()))
        assertFalse(Nuqta.supported(auxv(6L to 4096L, tail = ByteArray(12))))
        assertFalse(Nuqta.supported(File(folder.root, "no-such-auxv")))
        assertFalse(Nuqta.supported(folder.root))
    }

    @Test
    fun `this machine's auxv reads to its AT_NULL with an AT_HWCAP, and asking loads no library`() {
        // A plain unit run has no libnuqta.so on java.library.path, so any load would throw UnsatisfiedLinkError here.
        assertNotNull(Nuqta.hwcap(File("/proc/self/auxv")))
        assertEquals(Nuqta.supported(File("/proc/self/auxv")), Nuqta.supported())
    }

    @Test
    fun `a handle Nuqta did not make, or has freed, reaches no native code`() {
        // As above, any native call would throw UnsatisfiedLinkError here.
        Nuqta.free(42L)
        Nuqta.free(42L)
        Nuqta.stop(42L)
        assertEquals(0L, Nuqta.progress(42L))
        assertFalse(Nuqta.loading(42L))
        assertArrayEquals(LongArray(5), Nuqta.counts(42L))
        assertFalse(Nuqta.load(42L, "model.gguf", "mmproj.gguf", 4))
        assertEquals("no session", Nuqta.lastError())
        assertNull(Nuqta.read(42L, ByteArray(3), 1, 1) { })
        assertEquals("no session", Nuqta.lastError())
    }
}
