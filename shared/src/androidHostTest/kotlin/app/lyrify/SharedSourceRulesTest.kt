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
 * profile journeys. And no public name in commonMain or iosMain that the iPhone's Objective-C header would export as a
 * Darwin or POSIX macro, which clang expands there (`Invites.NAME_MAX` broke the A10 header, ios/spike CI cb3a1095).
 */
class SharedSourceRulesTest {
    @Test
    fun `common code imports nothing from the JDK or Android and has no JVM-only lock or volatile`() {
        val found = sources("src/commonMain", "src/commonTest").flatMap { source -> broken(source.readText()).map { "${source.name}: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `no name the iPhone's header exports is a Darwin or POSIX macro`() {
        val found = sources("src/commonMain", "src/iosMain").flatMap { source -> macroNames(source.readText()).map { "${source.name}: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `the macro scan finds what it bans`() {
        val probe = """
            |object Wren {
            |    const val NAME_MAX: Int = 40
            |    fun MIN(a: Int, b: Int) = a
            |    @ObjCName("PATH_MAX") val longest = 1
            |    private const val LINE_MAX = 2
            |    internal val YES = true
            |    @OptIn(ExperimentalObjCName::class)
            |    @ObjCName("argMax")
            |    const val ARG_MAX = 3
            |    @HiddenFromObjC val NULL = 0
            |    val maxName = 4 // NULL in a comment is fine
            |}
            |class BOOL
        """.trimMargin()
        assertEquals(listOf("NAME_MAX", "MIN", "PATH_MAX", "BOOL"), macroNames(probe))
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

    private fun sources(vararg roots: String): List<File> {
        return roots.map(::File).flatMap { dir ->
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

    /** The names [text]'s public declarations export to Objective-C, by their `@ObjCName` when they have one, that are macros. */
    private fun macroNames(text: String): List<String> = DECLARATION.findAll(codeOf(text)).mapNotNull { match ->
        val (head, name) = match.destructured
        (OBJC_NAME.find(head)?.groupValues?.get(1) ?: name).takeIf { it in MACROS && !HIDDEN.containsMatchIn(head) }
    }.toList()

    /** [text] without its `//` and `/* */` comments. */
    private fun codeOf(text: String): String = text.replace(Regex("""/\*[\s\S]*?\*/"""), "").lines().joinToString("\n") { it.substringBefore("//") }

    private companion object {
        val IMPORTS = Regex("""(?m)^\s*import\s+(java|javax|android|androidx|org\.junit)\.""")
        val SYNCHRONIZED = Regex("""@(kotlin\.jvm\.)?Synchronized\b""")
        val JVM_VOLATILE = Regex("""\bkotlin\.jvm\.Volatile\b""")
        val BARE_VOLATILE = Regex("""@Volatile\b""")
        val COMMON_VOLATILE = Regex("""(?m)^\s*import\s+kotlin\.concurrent\.Volatile\b""")

        /** A declaration with the annotations and modifiers before it, and its name. */
        val DECLARATION = Regex(
            """((?:@[\w.]+(?:\([^)]*\))?\s+|\b(?:private|internal|protected|public|const|override|lateinit|inline|data|enum|sealed|abstract|open|actual|expect|value|annotation|operator|infix|suspend|external)\s+)*)\b(?:val|var|fun|class|object|interface|typealias)\s+(?:<[^>]*>\s*)?(?:\w+\.)*(\w+)""",
        )
        val OBJC_NAME = Regex("""@(?:kotlin\.native\.)?ObjCName\(\s*(?:name\s*=\s*)?"(\w+)""")
        val HIDDEN = Regex("""\b(?:private|internal)\b|@(?:kotlin\.native\.)?HiddenFromObjC\b""")

        /** Darwin and POSIX macros a header could meet: limits.h and sys/syslimits.h, then the C and Objective-C basics. */
        val MACROS = setOf(
            "NAME_MAX", "PATH_MAX", "LINE_MAX", "ARG_MAX", "OPEN_MAX", "CHILD_MAX", "LINK_MAX", "PIPE_BUF", "NGROUPS_MAX", "IOV_MAX",
            "CHAR_BIT", "INT_MAX", "INT_MIN", "LONG_MAX", "LONG_MIN", "UINT_MAX", "ULONG_MAX",
            "TRUE", "FALSE", "YES", "NO", "NULL", "nil", "Nil", "EOF", "BUFSIZ", "MIN", "MAX", "ABS", "DEBUG", "BOOL",
        )
    }
}
