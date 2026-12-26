package app.lyrify.huddle

import app.lyrify.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Test builds use an unreachable server, only what ships the live one (app/build.gradle.kts, iosApp/project.yml). Reads the names, starts nothing. */
class TestHostTest {
    private val live = listOf("kjb-huddle.up.railway.app", "huddle.kjb.mostafade.com")
    private val none = listOf("huddle.invalid", "huddle.invalid")
    private val project = File("../iosApp/project.yml").readText()
    private val settings = project.substringAfter("\n    settings:\n").substringBefore("\n  KJBUITests:")
    private val configs = settings.substringAfter("\n      configs:\n", "")

    @Test
    fun `the build under test has no Huddle server`() = assertEquals(none, listOf(BuildConfig.HUDDLE_HOST, BuildConfig.HUDDLE_DOMAIN))

    @Test
    fun `the release build has the live ones`() = assertEquals("the last opens invite links", live + live.first(), File("build/reports/huddle-host-release.txt").readLines())

    @Test
    fun `the device tests' runner reads the installed app, not its own copy`() {
        val must = """
            package app.lyrify
            import androidx.test.runner.AndroidJUnitRunner
            class TestRunner : AndroidJUnitRunner() {
                init {
                    val hosts = listOf("HUDDLE_HOST", "HUDDLE_DOMAIN").map { BuildConfig::class.java.getField(it).get(null) }
                    check(hosts.all { it == "huddle.invalid" }) { "the installed KJB dev names ${'$'}hosts: install one built without -PhuddleHost" }
                }
            }
        """.trimIndent()
        val runner = File("src/androidTest/java/app/lyrify/TestRunner.kt").readText()
        assertEquals("word for word, on purpose", must, Regex("(?s)/\\*.*?\\*/").replace(runner, "").lines().filter(String::isNotBlank).joinToString("\n"))
        assertEquals(listOf("testInstrumentationRunner = \"app.lyrify.TestRunner\""), File("build.gradle.kts").readLines().filter { "testInstrumentationRunner" in it }.map(String::trim))
    }

    @Test
    fun `every script that starts device tests, or says how to, names that runner`() {
        val starts = File("../tools").listFiles { file -> file.extension == "sh" }!!.associate { script ->
            val lines = script.readLines()
            val runner = lines.firstOrNull { it.startsWith("RUNNER=") }.orEmpty().removePrefix("RUNNER=")
            script.name to lines.filter { "am instrument" in it }.map { it.replace("\"\$RUNNER\"", runner.trim('"')) }
        }.filterValues { it.isNotEmpty() }
        assertEquals(setOf("push-librivox-books.sh", "run-book-device-tests.sh"), starts.keys)
        for ((script, lines) in starts) for (line in lines) assertTrue("$script: $line", Regex(" app\\.lyrify\\.debug\\.test/app\\.lyrify\\.TestRunner( |$)").containsMatchIn(line))
    }

    @Test
    fun `the iPhone build its launch tests start has none either`() {
        for (key in listOf("Host", "Domain")) assertTrue("Info.plist takes the build's $key", "\n        KJBHuddle$key: \$(KJB_HUDDLE_${key.uppercase()})\n" in project)
        assertEquals(none, hosts(settings.substringBefore("\n      configs:\n")))
        assertEquals("Debug names no other", emptyList<String>(), hosts(configs.substringBefore("        Release:\n")))
        assertFalse("the scheme tests Debug", "config: Release" in project)
        assertEquals(listOf("KJBDebug.entitlements"), entitlements(configs.substringBefore("        Release:\n")))
        assertEquals(listOf("applinks:huddle.invalid"), links("KJBDebug.entitlements"))
    }

    @Test
    fun `the iPhone build stops on any other pair`() {
        val phase = project.substringBefore("\n    settings:\n").substringAfter("    preBuildScripts:\n      - name: Huddle's server\n", "").substringBefore("\n      - name:")
        assertTrue("runs in every build", phase.startsWith("        basedOnDependencyAnalysis: false\n"))
        val script = phase.substringAfter("        script: |\n").lines().map(String::trim).filterNot { it.startsWith("#") }
        val pairs = "\"Release ${live.joinToString(" ")}\"|\"Debug ${none.joinToString(" ")}\") ;;"
        assertEquals(listOf("case \"\$CONFIGURATION \$KJB_HUDDLE_HOST \$KJB_HUDDLE_DOMAIN\" in", pairs, "esac"), script.filterNot { it.startsWith("*) ") })
        assertTrue("the rest stop", Regex("\\*\\) echo \"[^\"]*\"; exit 1 ;;").matches(script[2]))
    }

    @Test
    fun `the iPhone build that ships has the live ones`() {
        assertEquals(live, hosts(configs.substringAfter("        Release:\n", "")))
        assertEquals(listOf("KJB.entitlements"), entitlements(settings.substringBefore("\n      configs:\n")))
        assertEquals(live.map { "applinks:$it" }, links("KJB.entitlements"))
        assertEquals("Release names no other", emptyList<String>(), entitlements(configs.substringAfter("        Release:\n", "")))
        val archive = File("../.github/workflows/ios.yml").readText().substringAfter("xcodebuild archive ").substringBefore("-archivePath")
        assertTrue("ios.yml archives Release", " -configuration Release " in archive)
    }

    private fun hosts(settings: String) = values("KJB_HUDDLE_(?:HOST|DOMAIN)", settings)

    private fun entitlements(settings: String) = values("CODE_SIGN_ENTITLEMENTS", settings)

    private fun links(file: String) = Regex("<string>(.*?)</string>").findAll(File("../iosApp/$file").readText().substringAfter("com.apple.developer.associated-domains").substringBefore("</array>")).map { it.groupValues[1] }.toList()

    private fun values(key: String, settings: String) = Regex("$key: (.*)").findAll(settings).map { it.groupValues[1] }.toList()
}
