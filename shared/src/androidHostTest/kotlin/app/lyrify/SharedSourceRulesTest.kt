package app.lyrify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The rules for the source sets of :shared the iPhone runs too, common and Apple's (lyrify-bench handoff/ios/design.md 3.1,
 * rules 1 and 2): no JDK, JUnit or Android imports (the iOS compile refuses them too, but this runs wherever the JVM tests
 * do), save androidx.sqlite (not its Android-only db and framework packages) and DataStore core, which are multiplatform
 * and back the iPhone's stores (I2a, G1), and no `@Synchronized` or JVM `@Volatile`, which compile in common code but do
 * nothing on Kotlin/Native (atomicfu's `synchronized` and `kotlin.concurrent.Volatile` instead). Read as text, comments
 * left out, as ProfileKeysTest reads the profile journeys. And no public name in their main sets that the iPhone's
 * Objective-C header would export as a Darwin or POSIX macro, which clang expands there (`Invites.NAME_MAX` broke the A10
 * header, ios/spike CI cb3a1095). :shared-ui's sources keep the same rules, but they may use Compose, which :shared's
 * may not, and lifecycle-runtime-compose, lifecycleScope (lifecycle-runtime's, Huddle's invite), Lifecycle and
 * repeatOnLifecycle (the player's clock) and navigationevent (the iPhone's back swipe), multiplatform too. The sets are
 * listed from the folders on disk, so a new one is read too.
 */
class SharedSourceRulesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `common code imports nothing from the JDK or Android and has no JVM-only lock or volatile`() {
        val found = iosSources(File("src")).flatMap { source -> broken(source.readText()).map { "${source.name}: $it" } } +
            iosSources(File("../shared-ui/src")).flatMap { source -> broken(source.readText(), UI_IMPORTS).map { "${source.name}: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `no name the iPhone's header exports is a Darwin or POSIX macro`() {
        val found = (iosSources(File("src"), "Main") + iosSources(File("../shared-ui/src"), "Main")).flatMap { source -> macroNames(source.readText()).map { "${source.name}: $it" } }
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
            |    val MAXPATHLEN = 1024
            |    init { val ABS = 5 }
            |    fun draw(outline: Int) {
            |        val shadow = outline
            |        listOf(1).map { val NULL = it }
            |        class Local { val MAX = 6 }
            |    }
            |    companion object { val NO = false }
            |    val outline: Int get() { val YES = 1; return YES }
            |    val kinds = listOf(Int::class).map { val MAX = it }
            |}
            |class BOOL(
            |    val count: Int = 1,
            |) {
            |    val DEBUG = true
            |}
            |class Wrapped(
            |    val a: Int,
            |) : Base(),
            |    Other {
            |    val LINE_MAX = 1
            |    init { val ABS = 2 }
            |    fun wrapped(
            |        b: Int,
            |    ): Int {
            |        val NULL = b
            |        return NULL
            |    }
            |}
            |object Kite {
            |    data class Point(val x: Int)
            |    val kinds = listOf(1).map { val MAX = it }
            |    object Marker
            |    val size: Int get() { val YES = 1; return YES }
            |    class Plain
            |    init { val ABS = 2 }
            |    val note = say("This object is gone")
            |    val drawn = listOf(1).map { val MAX = it }
            |    val painted = paint(Modifier.semantics { contentDescription = "a class" }) { val shadow = 1 }
            |    val open = say("{")
            |    val brace = '{'
            |    val YES = 1
            |}
            |class Leading
            |    : Base() {
            |    val NULL = 1
            |}
            |class Trailing :
            |    Base() {
            |    val nil = 1
            |}
        """.trimMargin()
        // A local (a function's, a lambda's even after a ::class, a brace-less class or a string saying class, init's, a
        // getter's, a local class's) reaches no header; a member, a companion's, one after a brace in a string or a
        // char, and the members of a class whose header wraps are still found.
        assertEquals(listOf("NAME_MAX", "MIN", "PATH_MAX", "MAXPATHLEN", "NO", "outline", "BOOL", "DEBUG", "LINE_MAX", "YES", "NULL", "nil"), macroNames(probe))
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
        assertEquals(emptyList<String>(), broken("import androidx.sqlite.SQLiteDriver\nimport androidx.datastore.core.okio.OkioStorage"))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.core.content.ContextCompat"))
        // androidx.sqlite's Android-only parts.
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.sqlite.db.SupportSQLiteDatabase"))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.sqlite.framework.FrameworkSQLiteOpenHelperFactory"))
        // Compose is :shared-ui's alone, and AndroidX's Android-only libraries are no one's.
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.compose.ui.Modifier"))
        assertEquals(emptyList<String>(), broken("import androidx.compose.ui.Modifier", UI_IMPORTS))
        assertEquals(emptyList<String>(), broken("import androidx.lifecycle.compose.LifecycleResumeEffect", UI_IMPORTS))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.lifecycle.compose.LifecycleResumeEffect"))
        assertEquals(listOf(UI_IMPORTS.pattern), broken("import androidx.lifecycle.ViewModel", UI_IMPORTS))
        // Of the rest of lifecycle, lifecycleScope, Lifecycle and repeatOnLifecycle alone.
        assertEquals(emptyList<String>(), broken("import androidx.lifecycle.lifecycleScope", UI_IMPORTS))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.lifecycle.lifecycleScope"))
        assertEquals(listOf(UI_IMPORTS.pattern), broken("import androidx.lifecycle.LifecycleOwner", UI_IMPORTS))
        assertEquals(listOf(UI_IMPORTS.pattern), broken("import androidx.lifecycle.lifecycleScopeOf", UI_IMPORTS))
        assertEquals(emptyList<String>(), broken("import androidx.lifecycle.Lifecycle", UI_IMPORTS))
        assertEquals(emptyList<String>(), broken("import androidx.lifecycle.repeatOnLifecycle", UI_IMPORTS))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.lifecycle.Lifecycle"))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.lifecycle.repeatOnLifecycle"))
        assertEquals(listOf(UI_IMPORTS.pattern), broken("import androidx.activity.compose.BackHandler", UI_IMPORTS))
        assertEquals(emptyList<String>(), broken("import androidx.navigationevent.NavigationEventHandler", UI_IMPORTS))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.navigationevent.NavigationEventHandler"))
        assertEquals(listOf(UI_IMPORTS.pattern), broken("import java.io.File", UI_IMPORTS))
    }

    @Test
    fun `a pattern that names letters or symbols is asked through regexText`() {
        val found = (iosSources(File("src"), "Main") + iosSources(File("../shared-ui/src"), "Main")).filter { namesLetters(it.readText()) }
            .map { "${it.name}: ask its \\p{..} pattern through regexText or String.cutMatches (Platform.kt)" }
        assertEquals(emptyList<String>(), found)
        assertTrue(namesLetters("val WORD = Regex(\"[^\\\\p{L}]\")\nval a = WORD.find(text)"))
        assertTrue(namesLetters("val HIDDEN = Regex(\"\\\\P{Cf}\")"))
        assertEquals(false, namesLetters("val WORD = Regex(\"\\\\p{L}\")\nval a = text.cutMatches(WORD)"))
        assertTrue("another cut is none", namesLetters("val WORD = Regex(\"\\\\p{L}\")\nval a = card.cut(3)"))
        assertTrue("a rare kanji is a digit to the iPhone", namesLetters("val YEAR = Regex(\"\\\\p{Nd}{4}\")"))
        assertEquals(false, namesLetters("val GAP = Regex(\"[\\\\s\\\\p{Z}]\") // \\\\p{L}"))
    }

    @Test
    fun `every source set the iPhone compiles is read, Android's are not`() {
        listOf("commonMain", "commonTest", "appleMain", "iosArm64Main", "iosTest", "androidMain", "androidHostTest").forEach { folder.newFolder(it).resolve("$it.kt").createNewFile() }
        assertEquals(listOf("appleMain.kt", "commonMain.kt", "commonTest.kt", "iosArm64Main.kt", "iosTest.kt"), iosSources(folder.root).map { it.name })
        assertEquals(listOf("appleMain.kt", "commonMain.kt", "iosArm64Main.kt"), iosSources(folder.root, "Main").map { it.name })
        assertThrows(AssertionError::class.java) { iosSources(folder.root.resolve("missing")) }
    }

    /** The Kotlin files of [src]'s source sets the iPhone compiles, main and test ones, or those whose names end in [kind]. */
    private fun iosSources(src: File, kind: String = ""): List<File> {
        val sets = src.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("android") && it.name.endsWith(kind) }.sorted()
        assertTrue("run from the shared module: no source set in ${src.absolutePath}", sets.isNotEmpty())
        return sets.flatMap { set -> set.walkTopDown().filter { it.isFile && it.extension == "kt" } }
    }

    /**
     * Whether [text] has a pattern by a kind of character (but spaces, none above U+FFFF) and never asks one
     * through regexText or cutMatches: the iPhone's Regex takes an emoji for a letter (Platform.kt). By file, so a second
     * pattern in it is not seen.
     */
    private fun namesLetters(text: String): Boolean = codeOf(text).let { CATEGORY.containsMatchIn(it) && !REGEX_TEXT.containsMatchIn(it) }

    /** The patterns [text] breaks; a bare `@Volatile` is the JVM's unless the file imports Kotlin's common one. */
    private fun broken(text: String, imports: Regex = IMPORTS): List<String> {
        val code = codeOf(text)
        val bare = BARE_VOLATILE.takeUnless { COMMON_VOLATILE.containsMatchIn(code) }
        return listOfNotNull(imports, SYNCHRONIZED, JVM_VOLATILE, bare).filter { it.containsMatchIn(code) }.map { it.pattern }
    }

    /**
     * The names [text]'s public declarations export to Objective-C, by their `@ObjCName` when they have one, that are
     * macros. A declaration in a function's body, a lambda, an init block or a getter is local and reaches no header: a
     * block is a type's body when the last of class, interface, object and fun in its head is one of the first three;
     * braces and keywords in string and char literals count for nothing. The head reaches back to the brace, semicolon
     * or line break before it, parentheses whole and past a break where the header wraps: after a comma or colon, or
     * before a colon. A header wrapped anywhere else (a where clause, a constructor or a brace on a line of its own, a
     * leading comma, type arguments) reads as a function's and its members are missed; no source wraps so, and the
     * iPhone build's header compile still catches a macro there.
     */
    private fun macroNames(text: String): List<String> {
        val code = codeOf(text)
        val walk = code.replace(STRING) { "\"" + " ".repeat(it.value.length - 2) + "\"" }
        val bodies = mutableListOf<IntRange>()
        val open = ArrayDeque<Pair<Int, Boolean>>()
        walk.forEachIndexed { at, char ->
            when (char) {
                '{' -> {
                    var from = at - 1
                    var depth = 0
                    while (from >= 0) {
                        val c = walk[from]
                        if (depth <= 0 && c in "{};\n") {
                            val wraps = c == '\n' &&
                                ((from - 1 downTo 0).firstOrNull { !walk[it].isWhitespace() }?.let { walk[it] in ",:" } == true ||
                                    (from + 1 until walk.length).firstOrNull { !walk[it].isWhitespace() }?.let { walk[it] == ':' } == true)
                            if (!wraps) break
                        }
                        if (c == ')') depth++ else if (c == '(') depth--
                        from--
                    }
                    open.addLast(at to (KEYWORD.findAll(walk.substring(from + 1, at)).lastOrNull()?.value ?: "fun").let { it == "fun" })
                }
                '}' -> open.removeLastOrNull()?.let { (from, body) -> if (body) bodies += from..at }
            }
        }
        return DECLARATION.findAll(code).filter { match -> bodies.none { match.range.first in it } }.mapNotNull { match ->
            val (head, name) = match.destructured
            (OBJC_NAME.find(head)?.groupValues?.get(1) ?: name).takeIf { it in MACROS && !HIDDEN.containsMatchIn(head) }
        }.toList()
    }

    /** [text] without its `//` and `/* */` comments. */
    private fun codeOf(text: String): String = text.replace(Regex("""/\*[\s\S]*?\*/"""), "").lines().joinToString("\n") { it.substringBefore("//") }

    private companion object {
        val IMPORTS = Regex("""(?m)^\s*import\s+(java|javax|android|androidx(?!\.sqlite\.(?!db\.|framework\.)|\.datastore\.core\.)|org\.junit)\.""")
        val UI_IMPORTS = Regex("""(?m)^\s*import\s+(java|javax|android|androidx(?!\.compose\.|\.lifecycle\.compose\.|\.lifecycle\.(?:Lifecycle|lifecycleScope|repeatOnLifecycle)\b|\.navigationevent\.)|org\.junit)\.""")
        val SYNCHRONIZED = Regex("""@(kotlin\.jvm\.)?Synchronized\b""")
        val JVM_VOLATILE = Regex("""\bkotlin\.jvm\.Volatile\b""")
        val BARE_VOLATILE = Regex("""@Volatile\b""")
        val COMMON_VOLATILE = Regex("""(?m)^\s*import\s+kotlin\.concurrent\.Volatile\b""")

        val CATEGORY = Regex("""\\[pP]\{(?!Z})""")
        val REGEX_TEXT = Regex("""\bregexText\(|\.cutMatches\(""")

        /** A declaration with the annotations and modifiers before it, and its name. */
        val DECLARATION = Regex(
            """((?:@[\w.]+(?:\([^)]*\))?\s+|\b(?:private|internal|protected|public|const|override|lateinit|inline|data|enum|sealed|abstract|open|actual|expect|value|annotation|operator|infix|suspend|external)\s+)*)\b(?:val|var|fun|class|object|interface|typealias)\s+(?:<[^>]*>\s*)?(?:\w+\.)*(\w+)""",
        )
        val STRING = Regex("""["](?:\\.|[^"\\\n])*["]|'(?:\\.|[^'\\\n])'""")
        val KEYWORD = Regex("""(?<!::)\b(?:class|interface|object|fun)\b""")
        val OBJC_NAME = Regex("""@(?:kotlin\.native\.)?ObjCName\(\s*(?:name\s*=\s*)?"(\w+)""")
        val HIDDEN = Regex("""\b(?:private|internal)\b|@(?:kotlin\.native\.)?HiddenFromObjC\b""")

        /**
         * Names the header's Foundation import may define: the C constants of Kotlin/Native's iOS platform klibs
         * (ios-sdk-constants.txt says how it was made), and the macros and typedef cinterop cannot make constants.
         */
        val MACROS = checkNotNull(SharedSourceRulesTest::class.java.getResource("/ios-sdk-constants.txt")) { "ios-sdk-constants.txt" }
            .readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.toSet() +
            setOf("YES", "NO", "NULL", "nil", "Nil", "MIN", "MAX", "ABS", "DEBUG", "BOOL")
    }
}
