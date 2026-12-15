package app.lyrify.llama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * Design D's pinned inputs: the prompt's exact bytes, as the GGUF's chat template writes them and as the scored host
 * harness sent them (models-eval/hostjni/nuqta_host.cpp: 210 bytes, the SHA-256 below), the image's byte length, how
 * the JNI takes arrays in, and the thread choice, the fast cores as the Nuqta app's performanceCores picks them.
 */
class NuqtaPromptTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the prompt is the scored harness's bytes`() {
        val expected = "<|im_start|>user\n<__media__>Transcribe the Arabic text in this image exactly as written. Include only " +
            "the diacritics (tashkeel) that are visible in the image.<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
        assertEquals(expected, String(Nuqta.PROMPT, Charsets.UTF_8))
        assertEquals(210, Nuqta.PROMPT.size)
        val sha = MessageDigest.getInstance("SHA-256").digest(Nuqta.PROMPT).joinToString("") { "%02x".format(it) }
        assertEquals("024060520fbcfb67f57720281ec849d78b4f8373595eb3a564c7a65494da93f6", sha)
    }

    @Test
    fun `a read refuses rgb that is not exactly width times height times 3 bytes`() {
        listOf(Triple(11, 2, 2), Triple(13, 2, 2), Triple(0, 0, 0), Triple(12, -2, -2)).forEach { (size, width, height) ->
            assertThrows(IllegalArgumentException::class.java) { Nuqta.read(0L, ByteArray(size), width, height) { } }
        }
    }

    @Test
    fun `the JNI copies its arrays and never holds a critical region, which a C++ exception could leave held`() {
        val jni = File("src/main/cpp/nuqta_jni.cpp").readText()
        listOf("GetPrimitiveArrayCritical", "GetStringCritical", "GetStringUTFChars", "GetStringChars", "ArrayElements").forEach { call -> assertFalse(call, call in jni) }
    }

    /** A cpu folder as /sys/devices/system/cpu has it, one cpu<n> per entry of [khz], null for a core with no cpufreq. */
    private fun cpus(vararg khz: Long?): File = folder.newFolder().apply {
        khz.forEachIndexed { n, max ->
            val core = File(this, "cpu$n").apply { mkdirs() }
            if (max != null) File(core, "cpufreq").apply { mkdirs() }.resolve("cpuinfo_max_freq").writeText("$max\n")
        }
        File(this, "cpufreq").mkdirs()
        File(this, "online").writeText("0-${khz.size - 1}\n")
    }

    @Test
    fun `the threads are the cores at 75 percent or more of the fastest`() {
        assertEquals(4, Nuqta.threads(cpus(1_800_000, 1_800_000, 1_800_000, 1_800_000, 2_400_000, 2_400_000, 2_400_000, 3_000_000), 8))
        assertEquals(3, Nuqta.threads(cpus(1_000_000, 2_249_999, 2_250_000, 2_250_000, 3_000_000), 5))
    }

    @Test
    fun `the count is held to 2 to 6`() {
        assertEquals(2, Nuqta.threads(cpus(1_800_000, 1_800_000, 1_800_000, 3_000_000), 4))
        assertEquals(6, Nuqta.threads(cpus(*Array<Long?>(8) { 2_000_000 }), 8))
    }

    @Test
    fun `a core whose frequency cannot be read is left out`() {
        assertEquals(3, Nuqta.threads(cpus(null, 2_000_000, 2_000_000, 2_000_000), 4))
    }

    @Test
    fun `with no frequency to read it takes 4 cores, or fewer when the phone has fewer`() {
        assertEquals(4, Nuqta.threads(cpus(null, null, null, null, null, null, null, null), 8))
        assertEquals(4, Nuqta.threads(File(folder.root, "no-cpu-folder"), 8))
        assertEquals(2, Nuqta.threads(File(folder.root, "no-cpu-folder"), 2))
    }
}
