package app.lyrify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The rules for :shared's commonMain and commonTest, which the iPhone runs too (lyrify-bench handoff/ios/design.md 3.1, rules 1
 * and 2): no JDK, JUnit or Android imports (the iOS compile refuses them too, but this runs wherever the JVM tests do), and no
 * `@Synchronized` or JVM `@Volatile`, which compile in common code but do nothing on Kotlin/Native (atomicfu's
 * `synchronized` and `kotlin.concurrent.Volatile` instead). Read as text, comments left out, as ProfileKeysTest reads the
 * profile journeys.
 */
class SharedSourceRulesTest {
    @Test
    fun `common code imports nothing from the JDK or Android and has no JVM-only lock or volatile`() {
        val found = sources().flatMap { source -> broken(source.readText()).map { "${source.name}: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `the scan finds what it bans`() {
        val bad = """
            |import java.io.File
            |import android.os.SystemClock
            |import org.junit.Test
            |// import javax.crypto.Cipher in a comment is fine
            |class Probe {
            |    @Synchronized fun tick() = Unit
            |    @Volatile var ticks = 0
            |    @kotlin.jvm.Volatile var at = 0L
            |}
        """.trimMargin()
        assertEquals(listOf(IMPORTS, SYNCHRONIZED, JVM_VOLATILE, BARE_VOLATILE).map { it.pattern }, broken(bad))
        assertEquals(emptyList<String>(), broken("@file:kotlin.jvm.JvmName(\"WrenShared\")\nimport kotlin.concurrent.Volatile\nclass Auk { @Volatile var ticks = 0 }"))
    }

    private fun sources(): List<File> {
        return listOf(File("src/commonMain"), File("src/commonTest")).flatMap { dir ->
            assertTrue("run from the shared module: ${dir.absolutePath}", dir.isDirectory)
            dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
    }

    /** The patterns [text] breaks; a bare `@Volatile` is the JVM's unless the file imports Kotlin's common one. */
    private fun broken(text: String): List<String> {
        val code = codeOf(text)
        val bare = BARE_VOLATILE.takeUnless { COMMON_VOLATILE.containsMatchIn(code) }
        return listOfNotNull(IMPORTS, SYNCHRONIZED, JVM_VOLATILE, bare).filter { it.containsMatchIn(code) }.map { it.pattern }
    }

    /** [text] without its `//` and `/* */` comments. */
    private fun codeOf(text: String): String = text.replace(Regex("""/\*[\s\S]*?\*/"""), "").lines().joinToString("\n") { it.substringBefore("//") }

    private companion object {
        val IMPORTS = Regex("""(?m)^\s*import\s+(java|javax|android|androidx|org\.junit)\.""")
        val SYNCHRONIZED = Regex("""@(kotlin\.jvm\.)?Synchronized\b""")
        val JVM_VOLATILE = Regex("""\bkotlin\.jvm\.Volatile\b""")
        val BARE_VOLATILE = Regex("""@Volatile\b""")
        val COMMON_VOLATILE = Regex("""(?m)^\s*import\s+kotlin\.concurrent\.Volatile\b""")
    }
}
