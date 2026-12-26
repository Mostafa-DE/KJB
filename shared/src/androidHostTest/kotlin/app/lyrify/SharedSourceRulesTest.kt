package app.lyrify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The rules for the source sets of :shared the iPhone runs too, common and Apple's (lyrify-bench handoff/ios/design.md 3.1,
 * rules 1 and 2): no JDK, JUnit or Android imports (the iOS compile refuses them too, but this runs wherever the JVM tests
 * do), save androidx.sqlite (not its Android-only db and framework packages) and DataStore core, which are multiplatform
 * and back the iPhone's stores (I2a, G1), and no `@Synchronized` or JVM `@Volatile`, which compile in common code but do
 * nothing on Kotlin/Native (atomicfu's `synchronized` and `kotlin.concurrent.Volatile` instead). Read as text, comments
 * left out, as ProfileKeysTest reads the profile journeys. And no public name in their main sets that the iPhone's
 * Objective-C header would export as a Darwin or POSIX macro, which clang expands there (`Invites.NAME_MAX` broke the A10
 * header, ios/spike CI cb3a1095). Every test class of :shared's that only the iPhone has ends in IosTest, one without a
 * clock too: shared/build.gradle.kts runs those alone, as Apple's network and player keep real time and fail beside the
 * long CPU-bound tests, and a test's name is all its filter can go by. :shared-ui's sources keep the same rules, but they
 * may use Compose, which :shared's may not, and lifecycle-runtime-compose, lifecycleScope (lifecycle-runtime's, Huddle's
 * invite), Lifecycle and repeatOnLifecycle (the player's clock), withResumed (a sheet that comes back), an owner and registry of a test's own and
 * navigationevent (the iPhone's back swipe), multiplatform too. Only the library graph names Documents, which the Files app shows: KJB's own data stays out of it.
 * The iPhone's share sheet is made in one place, and in no test. The sets are listed from the folders on disk, so a new
 * one is read too. And what the iPhone app tells Apple of itself: its privacy manifest names exactly the data the
 * server keeps and the uses written down here, and its two purpose strings aren't empty. Its notification extension keeps
 * to Apple's own modules, logs nothing, asks the server for the inbox alone, and may read KJB's keychain group.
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
        // Of the rest of lifecycle, lifecycleScope, Lifecycle, its owner and registry, repeatOnLifecycle and withResumed alone.
        assertEquals(emptyList<String>(), broken("import androidx.lifecycle.lifecycleScope", UI_IMPORTS))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.lifecycle.lifecycleScope"))
        assertEquals(emptyList<String>(), broken("import androidx.lifecycle.LifecycleOwner\nimport androidx.lifecycle.LifecycleRegistry", UI_IMPORTS))
        assertEquals(listOf(UI_IMPORTS.pattern), broken("import androidx.lifecycle.LifecycleService", UI_IMPORTS))
        assertEquals(listOf(UI_IMPORTS.pattern), broken("import androidx.lifecycle.lifecycleScopeOf", UI_IMPORTS))
        assertEquals(emptyList<String>(), broken("import androidx.lifecycle.Lifecycle", UI_IMPORTS))
        assertEquals(emptyList<String>(), broken("import androidx.lifecycle.repeatOnLifecycle", UI_IMPORTS))
        assertEquals(emptyList<String>(), broken("import androidx.lifecycle.withResumed", UI_IMPORTS))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.lifecycle.Lifecycle"))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.lifecycle.repeatOnLifecycle"))
        assertEquals(listOf(UI_IMPORTS.pattern), broken("import androidx.activity.compose.BackHandler", UI_IMPORTS))
        assertEquals(emptyList<String>(), broken("import androidx.navigationevent.NavigationEventHandler", UI_IMPORTS))
        assertEquals(listOf(IMPORTS.pattern), broken("import androidx.navigationevent.NavigationEventHandler"))
        assertEquals(listOf(UI_IMPORTS.pattern), broken("import java.io.File", UI_IMPORTS))
    }

    @Test
    fun `only the library graph names the iPhone's Documents folder`() {
        val swift = File("../iosApp/Sources").walkTopDown().filter { it.extension == "swift" }.toList()
        assertTrue("run from the shared module: no Swift source", swift.isNotEmpty())
        val found = (iosSources(File("src"), "Main") + iosSources(File("../shared-ui/src"), "Main") + swift).filter { DOCUMENTS.containsMatchIn(codeOf(it.readText())) }.map { it.name }
        assertEquals(listOf("LibraryGraph.ios.kt"), found)

        listOf("NSDocumentDirectory", "FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)", "URL.documentsDirectory", "home / \"Documents\"", "\"${'$'}home/Documents/songs\"").forEach { assertTrue(it, DOCUMENTS.containsMatchIn(codeOf(it))) }
        listOf("// KJB's Documents folder", "NSApplicationSupportDirectory", "const val DOCUMENTS = \"kjb-docs:/\"").forEach { assertFalse(it, DOCUMENTS.containsMatchIn(codeOf(it))) }
    }

    @Test
    fun `Swift hands on a delete's own Messaging code as it is and starts Firebase and asks Apple only when Kotlin asks`() {
        // SwiftTokens reads 6, "no address to delete", which the public MessagingError leaves out: by its cases it would come as unknown.
        val firebase = codeOf(File("../iosApp/Sources/KJBApp.swift").readText()).substringAfter("class HuddleFirebase")
        val delete = firebase.substringAfter("func deleteToken(").substringBefore("\n    }\n").replace(Regex("\\s+"), " ")
        assertTrue(delete, "answer((error as NSError?).map { KotlinInt(int: $0.domain == MessagingErrorDomain ? Int32(truncatingIfNeeded: $0.code) : 0) })" in delete)

        for ((call, step) in listOf("FirebaseApp.configure" to "start", "registerForRemoteNotifications" to "register")) {
            val calls = File("../iosApp/Sources").walkTopDown().filter { it.extension == "swift" }.sumOf { codeOf(it.readText()).split(call).size - 1 }
            assertEquals("one $call in all of the app's Swift", 1, calls)
            assertTrue("$call in the step Kotlin asks for", call in firebase.substringAfter("func $step(").substringBefore("\n    }\n"))
        }
    }

    @Test
    fun `Apple's token come before Firebase is started is kept in Swift and handed over as it starts`() {
        // Asked for before its start, Firebase Messaging ends the app.
        val firebase = codeOf(File("../iosApp/Sources/KJBApp.swift").readText()).substringAfter("class HuddleFirebase")
        val come = firebase.substringAfter("func registered(").substringBefore("\n    }\n").replace(Regex("\\s+"), " ")
        assertTrue(come, "if started { Messaging.messaging().apnsToken = token } else { early = token }" in come)
        val start = firebase.substringAfter("func start(").substringBefore("\n    }\n").substringAfter("FirebaseApp.configure")
        assertTrue(start, "if let early = self.early { Messaging.messaging().apnsToken = early }" in start)
        val given = File("../iosApp/Sources").walkTopDown().filter { it.extension == "swift" }.sumOf { Regex("""apnsToken\s*=[^=]""").findAll(codeOf(it.readText())).count() }
        assertEquals("Apple's token is handed over in these two places alone", 2, given)

        // One answer held, the last one asked for: the try before has given up.
        assertTrue("private var registering: ((KotlinBoolean) -> Void)?" in firebase)
        val register = firebase.substringAfter("func register(").substringBefore("\n    }\n")
        assertTrue("self.registering = answer" in register)
        assertEquals("asked for, given at once, or held: nowhere else", 3, Regex("""\banswer\b""").findAll(register).count())
        assertTrue(come, come.trimEnd().endsWith("registering?(KotlinBoolean(bool: token != nil)) registering = nil"))
    }

    @Test
    fun `the iPhone's share sheet is made in one place, for shareSheetOn, and in no test`() {
        val found = (iosSources(File("src")) + iosSources(File("../shared-ui/src"))).flatMap { source -> shareSheets(source.readText()).map { "${source.name}: $it" } }
        assertEquals(listOf("UiGraph.ios.kt: for shareSheetOn"), found)

        assertEquals(listOf("for shareSheetOn"), shareSheets("top.presentViewController(shareSheetOn(top, UIActivityViewController(items, null)), animated = true, completion = null)"))
        assertEquals(listOf("alone"), shareSheets("top.presentViewController(UIActivityViewController(items, null), animated = true, completion = null)"))
        assertEquals(listOf("alone", "alone"), shareSheets("val sheet = UIActivityViewController(items, null)\nval made = ::UIActivityViewController"))
        assertEquals(emptyList<String>(), shareSheets("import platform.UIKit.UIActivityViewController\n// UIActivityViewController(items, null)\nval up = top is UIActivityViewController"))
    }

    @Test
    fun `the iPhone's privacy manifests name what the server keeps and these uses and no others`() {
        val app = mapOf("FileTimestamp" to listOf("C617.1", "3B52.1", "DDA9.1"), "DiskSpace" to listOf("E174.1"), "UserDefaults" to listOf("CA92.1"))
        // Whole, so a list of tracking domains would show too.
        for ((folder, uses) in mapOf("Sources" to app, "Notify" to mapOf("UserDefaults" to listOf("CA92.1")))) assertEquals(
            folder,
            mapOf(
                "NSPrivacyTracking" to false,
                "NSPrivacyCollectedDataTypes" to listOf("EmailsOrTextMessages", "DeviceID").map { type ->
                    mapOf(
                        "NSPrivacyCollectedDataType" to "NSPrivacyCollectedDataType$type",
                        "NSPrivacyCollectedDataTypeLinked" to false,
                        "NSPrivacyCollectedDataTypeTracking" to false,
                        "NSPrivacyCollectedDataTypePurposes" to listOf("NSPrivacyCollectedDataTypePurposeAppFunctionality"),
                    )
                },
                "NSPrivacyAccessedAPITypes" to uses.map { (category, reasons) -> mapOf("NSPrivacyAccessedAPIType" to "NSPrivacyAccessedAPICategory$category", "NSPrivacyAccessedAPITypeReasons" to reasons) },
            ),
            plistOf("$folder/PrivacyInfo.xcprivacy"),
        )
    }

    @Test
    fun `the notification extension uses Apple's modules alone and logs nothing and asks for the inbox alone`() {
        val code = File("../iosApp/Notify").listFiles { file -> file.extension == "swift" }!!.associate { it.name to codeOf(it.readText()) }
        assertEquals(setOf("Inbox.swift", "NotificationService.swift", "Notice.swift", "NotifyItem.swift"), code.keys)
        assertEquals(setOf("CryptoKit", "Foundation", "Security", "UserNotifications"), code.values.flatMap { Regex("(?m)^import (\\S+)").findAll(it).map { found -> found.groupValues[1] } }.toSet())
        val logs = Regex("\\b(print|debugPrint|dump|NSLog|os_log|Logger|OSLog|fputs|assertionFailure|fatalError)\\b")
        assertEquals(emptyList<String>(), code.flatMap { (name, text) -> logs.findAll(text).map { "$name: ${it.value}" } })
        assertEquals(listOf("api/v1/messages/inbox"), code.values.flatMap { Regex("\"(api/[^\"]*)\"").findAll(it).map { found -> found.groupValues[1] } })
    }

    @Test
    fun `the notification extension may read KJB's keychain group and KJB's own entitlements name none`() {
        assertEquals(mapOf("keychain-access-groups" to listOf("\$(AppIdentifierPrefix)app.lyrify.kjb")), plistOf("KJBNotify.entitlements"))
        for (own in listOf("KJB.entitlements", "KJBDebug.entitlements")) assertFalse(own, "keychain" in File("../iosApp/$own").readText())
        // A group named in code would need the team in it.
        assertFalse("kSecAttrAccessGroup" in File("../iosApp/Notify/NotifyItem.swift").readText())
    }

    /** iosApp's [file] without the DTD its first lines name, which is on Apple's server. */
    private fun plistOf(file: String): Any = plist(
        DocumentBuilderFactory.newInstance().apply { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            .newDocumentBuilder().parse(File("../iosApp/$file")).documentElement.parts().single(),
    )

    @Test
    fun `the iPhone app has a text for the camera, the microphone and the Music app, and plays on in the background`() {
        val project = File("../iosApp/project.yml").readLines()
        fun said(key: String) = project.singleOrNull { it.trim().startsWith("$key:") }.orEmpty().substringAfter(':').substringBefore(" #").trim(' ', '"', '\'')
        // Without the Music app's text iOS ends KJB when it asks for its songs; Compose brings the other two (project.yml).
        listOf("NSCameraUsageDescription", "NSMicrophoneUsageDescription", "NSAppleMusicUsageDescription").forEach { key -> assertTrue(key, said(key).isNotEmpty()) }
        assertEquals("UIBackgroundModes", "[audio]", said("UIBackgroundModes"))
    }

    @Test
    fun `a pattern that names a kind of character or a word's edge is asked through regexText in the file that writes it`() {
        val found = (iosSources(File("src"), "Main") + iosSources(File("../shared-ui/src"), "Main")).flatMap { source -> askedAsItIs(source.readText()).map { "${source.name}: $it" } } - OWN_WORDS
        assertEquals("ask these through regexText or String.cutMatches (Platform.kt)", emptyList<String>(), found)
    }

    @Test
    fun `the pattern scan finds each use of the text as it is`() {
        val probe = """
            |private const val LETTERS: String = "\\p{L}\\p{N}"
            |private const val GAP: String = "[\\s\\p{Z}]"
            |private val WORD = Regex("[^${'$'}LETTERS]+")
            |private val LIVE = Regex(
            |    "\\blive (now)?" +
            |        "\\b",
            |    RegexOption.IGNORE_CASE,
            |)
            |private val YEAR: Regex = Regex("\\p{Nd}{4}")
            |private val GAPS = Regex("${'$'}GAP+|\\p{Cc}|\\d") // \\p{L}
            |private val rule: Regex? = made(rules)
            |fun a(text: String) = LIVE.containsMatchIn(regexText(text)) && !LIVE.containsMatchIn(text)
            |fun b(text: String) = text.cutMatches(WORD).replace(WORD, "")
            |fun c(text: String) = text.replace(GAPS, " ").cut(YEAR)
            |fun d(text: String) = if (rule == null) null else rule?.find(regexText(text)) ?: rule.find(text)
            |fun e(text: String) = Regex("\\w").find(text)
            |fun f(text: String) = "WORD".let(WORD::find)
        """.trimMargin()
        assertEquals(listOf("Regex(\"\\\\w\")", "WORD, \"\")", "WORD::find)", "LIVE.containsMatchIn(text)", "YEAR)", "rule.find(text)"), askedAsItIs(probe))
    }

    @Test
    fun `a test class only the iPhone runs is named IosTest, so it runs alone before the others`() {
        val found = iosSources(File("src"), "Test").filterNot { "/commonTest/" in it.path }.flatMap { misnamed(it.readText()) }
        assertEquals("rename each to end in IosTest: shared/build.gradle.kts runs only those by themselves, away from the load of the others", emptyList<String>(), found)
        val probe = """
            |@OptIn(ExperimentalForeignApi::class) class AukIosTest {
            |    @Test
            |    fun a() = Unit
            |    class Inner { @Test fun b() = Unit }
            |}
            |private class Fake
            |class KiteTest {
            |    @Test fun c() = Unit
            |}
            |@OptIn(ExperimentalForeignApi::class) class WrenTest {
            |    @Test fun d() = Unit
            |}
            |@Suppress("unused", names = arrayOf("x")) internal class RookTest {
            |    @Test fun e() = Unit
            |}
            |object KitTest {
            |    @Test fun f() = Unit
            |}
            |object Nest {
            |    class LarkTest {
            |        @Test fun g() = Unit
            |    }
            |}
        """.trimMargin()
        assertEquals(listOf("KiteTest", "WrenTest", "RookTest", "KitTest", "Nest"), misnamed(probe))
    }

    @Test
    fun `the iPhone's test run names each module with tests for it`() {
        val modules = File("..").listFiles().orEmpty().filter { module ->
            module.resolve("src").listFiles().orEmpty().any { set -> forIphone(set, "Test") && set.walkTopDown().any { it.extension == "kt" && "@Test" in it.readText() } }
        }.map { it.name }.sorted()
        val workflow = File("../.github/workflows/ios-test.yml").readText()
        assertEquals("name them in ios-test.yml's Gradle command and its count", emptyList<String>(), unnamed(workflow, modules))
        assertEquals(listOf("command: [shared, shared-ui]", "count: [shared, shared-ui]"), unnamed(workflow, modules + "shared-wren"))
    }

    @Test
    fun `the parts of the iPhone's tests are there and name tests that exist`() {
        val build = File("build.gradle.kts").readText()
        val tests = iosSources(File("src"), "Test").map { it.readText() }
        assertEquals(emptyList<String>(), brokenParts(build, tests))
        PARTS.forEach { assertEquals(listOf("gone: $it"), brokenParts(build.replace(it, ""), tests)) }
        assertEquals(listOf("no test: app.lyrify.huddle.WrenTest.*"), brokenParts(build.replace("TimelineCheckTest", "WrenTest"), tests))
        assertEquals(listOf("no test: app.lyrify.huddle.CampRuleDTest.Wren case*"), brokenParts(build.replace("T-A11-17 case", "Wren case"), tests))
    }

    @Test
    fun `every source set the iPhone compiles is read, Android's are not`() {
        listOf("commonMain", "commonTest", "appleMain", "iosArm64Main", "iosTest", "androidMain", "androidHostTest").forEach { folder.newFolder(it).resolve("$it.kt").createNewFile() }
        assertEquals(listOf("appleMain.kt", "commonMain.kt", "commonTest.kt", "iosArm64Main.kt", "iosTest.kt"), iosSources(folder.root).map { it.name })
        assertEquals(listOf("appleMain.kt", "commonMain.kt", "iosArm64Main.kt"), iosSources(folder.root, "Main").map { it.name })
        assertThrows(AssertionError::class.java) { iosSources(folder.root.resolve("missing")) }
    }

    /** A property list's [value]: a map, a list, a string or a Boolean. */
    private fun plist(value: Element): Any = when (value.tagName) {
        "dict" -> value.parts().chunked(2).associate { (key, of) -> key.textContent to plist(of) }
        "array" -> value.parts().map(::plist)
        "true", "false" -> value.tagName == "true"
        else -> value.textContent
    }

    private fun Element.parts(): List<Element> = (0 until childNodes.length).map(childNodes::item).filterIsInstance<Element>()

    /** The Kotlin files of [src]'s source sets the iPhone compiles, main and test ones, or those whose names end in [kind]. */
    private fun iosSources(src: File, kind: String = ""): List<File> {
        val sets = src.listFiles().orEmpty().filter { forIphone(it, kind) }.sorted()
        assertTrue("run from the shared module: no source set in ${src.absolutePath}", sets.isNotEmpty())
        return sets.flatMap { set -> set.walkTopDown().filter { it.isFile && it.extension == "kt" } }
    }

    private fun forIphone(set: File, kind: String): Boolean = set.isDirectory && !set.name.startsWith("android") && set.name.endsWith(kind)

    /** The places of ios-test.yml that name other modules than [modules]: its Gradle command, and its count of the tests that ran. */
    private fun unnamed(workflow: String, modules: List<String>): List<String> {
        val code = workflow.lines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
        val counted = Regex("""for module in \(([^)]*)\):""").find(code)?.groupValues?.get(1).orEmpty()
        return listOf("command" to Regex(""":([\w-]+):iosSimulatorArm64Test\b""").findAll(code), "count" to Regex("""["]([\w-]+)["]""").findAll(counted))
            .map { (place, names) -> place to names.map { it.groupValues[1] }.sorted().toList() }
            .filter { (_, names) -> names != modules }.map { (place, names) -> "$place: $names" }
    }

    /** What [build], shared/build.gradle.kts, has lost of its [PARTS], and the parts' names no test of [tests] has. */
    private fun brokenParts(build: String, tests: List<String>): List<String> {
        val code = codeOf(build)
        val lost = PARTS.filterNot { it in code }.map { "gone: $it" }
        return lost + Regex("""["]([\w.]+)\.(\w+)\.([^"*]*)\*["]""").findAll(code).filter { part ->
            val (home, name, test) = part.destructured
            tests.none { "package $home\n" in it && Regex("(?m)^class $name\\b[\\s\\S]*\\bfun `?${Regex.escape(test)}").containsMatchIn(it) }
        }.map { "no test: ${it.value.trim('"')}" }
    }

    /**
     * Each UIActivityViewController [text] makes, and whether it is shareSheetOn's argument: on an iPad iOS stops an app
     * that shows one with no place to stand, and in a test binary, no app, making one stops the process.
     */
    private fun shareSheets(text: String): List<String> = SHARE_SHEET.findAll(codeOf(text)).map { if (it.groupValues[1].isEmpty()) "alone" else "for shareSheetOn" }.toList()

    /**
     * Where [text] asks a pattern that names a kind of character ([KIND]) anything but a regexText, or cutMatches, which
     * asks one: the iPhone's Regex takes an emoji for a letter, and half a rare kanji for none (Platform.kt). A val that is a
     * Regex by its type alone may name one. Not seen: a use in another file than the pattern's, a pattern handed on as a
     * parameter, and a val of neither `Regex(` nor a written type (`= made(rules)`, `= "...".toRegex()`).
     */
    private fun askedAsItIs(text: String): List<String> {
        val code = codeOf(text)
        val walk = code.replace(LITERAL) { " ".repeat(it.value.length) }
        val parts = PART.findAll(code).fold(emptyList<String>()) { known, part -> if (namesKind(part.groupValues[2], known)) known + part.groupValues[1] else known }
        val made = MADE.findAll(walk).filter { namesKind(code.substring(it.range.first, closing(walk, it.range.last)), parts) }
            .map { it.range.first to NAMED.find(walk.substring(0, it.range.first))?.groupValues?.get(1) }.toList()
        val unnamed = made.filter { it.second == null }.map { it.first }
        val typed = TYPED.findAll(walk).map { it.groupValues[1] }.toSet()
        val uses = (made.mapNotNull { it.second } + typed).distinct().flatMap { name ->
            Regex("""(?<!\bval )\b$name\b""").findAll(walk).map { it.range }.filter { use ->
                val after = walk.substring(use.last + 1)
                !walk.substring(0, use.first).endsWith(".cutMatches(") && !ASKED.containsMatchIn(after) && (name !in typed || HANDED.containsMatchIn(after))
            }.map { it.first }
        }
        return (unnamed + uses).map { code.substring(it).substringBefore('\n').let { line -> line.take(line.indexOf(')') + 1).ifEmpty { line } } }
    }

    private fun namesKind(pattern: String, parts: List<String>): Boolean = KIND.containsMatchIn(pattern) || parts.any { Regex("""\$\{?$it\b""").containsMatchIn(pattern) }

    /** Where the parenthesis at [open] in [walk] closes. */
    private fun closing(walk: String, open: Int): Int {
        var depth = 0
        return (open until walk.length).firstOrNull { at ->
            if (walk[at] == '(') depth++ else if (walk[at] == ')') depth--
            depth == 0
        } ?: walk.length
    }

    /** The top-level classes and objects of [text] with a test in them or in a class of theirs that shared/build.gradle.kts's run of `*IosTest` would miss. */
    private fun misnamed(text: String): List<String> = codeOf(text).split(Regex("(?m)^(?=$TOP_LEVEL)")).filter { "@Test" in it }
        .map { Regex(TOP_LEVEL).find(it)!!.groupValues[1] }.filterNot { it.endsWith("IosTest") }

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
        val UI_IMPORTS = Regex("""(?m)^\s*import\s+(java|javax|android|androidx(?!\.compose\.|\.lifecycle\.compose\.|\.lifecycle\.(?:Lifecycle|LifecycleOwner|LifecycleRegistry|lifecycleScope|repeatOnLifecycle|withResumed)\b|\.navigationevent\.)|org\.junit)\.""")
        val SYNCHRONIZED = Regex("""@(kotlin\.jvm\.)?Synchronized\b""")
        val JVM_VOLATILE = Regex("""\bkotlin\.jvm\.Volatile\b""")
        val BARE_VOLATILE = Regex("""@Volatile\b""")
        val DOCUMENTS = Regex("""NSDocumentDirectory|\.documentDirectory\b|\bdocumentsDirectory\b|"[^"\n]*\bDocuments\b""")
        val SHARE_SHEET = Regex("""(\bshareSheetOn\(\s*\w+,\s*)?(?:\bUIActivityViewController\(|::UIActivityViewController\b)""")
        val COMMON_VOLATILE = Regex("""(?m)^\s*import\s+kotlin\.concurrent\.Volatile\b""")

        /** What makes :shared's iPhone tests run in parts (shared/build.gradle.kts): the real clocks' filter, and the parts after them. */
        val PARTS = listOf("val real = \"*IosTest.*\"", "filter.includeTestsMatching(real)", "main.configure { finalizedBy(part) }")

        /** A class or object with the annotations and modifiers on its line, and its name. */
        const val TOP_LEVEL: String = """(?:@[\w.]+(?:\((?:[^()\n]|\([^()\n]*\))*\))? +|\w+ +)*(?:class|object) +(\w+)"""

        /** What the iPhone's Regex reads wrong above U+FFFF; not `\p{Cc}`, `\p{Z}`, `\s` and `\d`, which half a character never is. */
        val KIND = Regex("""\\(?:[bBwW]|[pP]\{(?!Cc}|Z}))""")
        val LITERAL = Regex("""["]{3}[\s\S]*?["]{3,}|["](?:\\.|[^"\\\n])*["]|'(?:\\.|[^'\\\n])'""")
        val PART = Regex("""\bconst val (\w+)(?:: String)? = (.+)""")
        val MADE = Regex("""\bRegex\(""")
        val NAMED = Regex("""\bval (\w+)(?:: Regex)? = $""")
        val TYPED = Regex("""\bval (\w+): Regex\b(?! = Regex\()""")
        val ASKED = Regex("""^\??\.\w+\(regexText\(""")
        val HANDED = Regex("""^(?:(?:\?|!!)?\.\w+\(|::|[,)])""")

        /** Asked of KJB's own SQL alone. */
        val OWN_WORDS = setOf("PlayLog.kt: ADD_COLUMN.matchEntire(sql)")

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
