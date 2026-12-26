package app.lyrify.huddle

import app.lyrify.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** Test builds use an unreachable server, only what ships the live one (app/build.gradle.kts, iosApp/project.yml). Reads the names; of the device scripts it starts, adb and curl are fakes. */
class TestHostTest {
    @get:Rule val temp = TemporaryFolder()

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
    fun `no script asks adb for anything before it is told an emulator, or a real phone by its own switch`() {
        val adb = File("../tools").listFiles(File::isFile)!!.filter { Regex("(?i)\\badb\\b") in it.readText() }.map { it.name }
        assertEquals("a new one needs the same guard, and its runs here", setOf("push-librivox-books.sh", "run-book-device-tests.sh"), adb.toSet())
        val runs = listOf(listOf("push-librivox-books.sh"), listOf("push-librivox-books.sh", "--remove"), listOf("run-book-device-tests.sh"), listOf("run-book-device-tests.sh", "--install"))
        for (run in runs) {
            for (serial in listOf(null, "", "RFAKE123", "192.0.2.1:5555", "emulator-", "emulator-5554:5555", "my-emulator-5554")) {
                assertEquals("$run on $serial", 2 to emptyList<String>(), asked(run, serial))
            }
            assertEquals("$run on a phone nobody named", 2 to emptyList<String>(), asked(run + "--real-phone", null))
        }
        for (run in runs.drop(1)) {
            assertEquals("$run on an emulator", "adb get-state", asked(run, "emulator-5554").second.firstOrNull())
            assertEquals("$run on a real phone", "adb get-state", asked(run + "--real-phone", "RFAKE123").second.firstOrNull())
        }
    }

    /** A script's exit code and what it asked of adb and curl, both fakes: a phone may be on this machine's real adb, so none is in reach. */
    private fun asked(run: List<String>, serial: String?): Pair<Int, List<String>> {
        val script = File("../tools/${run.first()}")
        assertFalse("${script.name} names an adb by its path, or sets a PATH", Regex("/adb\\b|\\bPATH=").containsMatchIn(script.readText()))
        val system = listOf("/usr/bin", "/bin")
        for (folder in system) assertFalse("a real adb behind the fake one, in $folder", File(folder, "adb").exists())
        val home = temp.newFolder()
        val calls = File(home, "calls")
        for (name in listOf("adb", "curl")) {
            val fake = File(home, name).apply { writeText("#!/bin/sh\necho \"$name $*\" >> '$calls'\n[ \"$1\" != get-state ] || echo device\n") }
            assertTrue("the fake $name can be started", fake.setExecutable(true) && fake.canExecute())
        }
        val start = ProcessBuilder(listOf("/bin/bash", script.path) + run.drop(1)).redirectErrorStream(true).redirectOutput(File(home, "said"))
        start.environment().run {
            clear()
            this["PATH"] = (listOf("$home") + system).joinToString(":")
            this["HOME"] = "$home"
            this["OUT"] = "$home/out"
            serial?.let { this["ANDROID_SERIAL"] = it }
        }
        val started = start.start()
        val ended = started.waitFor(30, TimeUnit.SECONDS)
        if (!ended) started.destroyForcibly()
        assertTrue("$run on $serial ends", ended)
        return started.exitValue() to if (calls.exists()) calls.readLines() else emptyList()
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

    @Test
    fun `the iPhone's notification extension has KJB's own server in each build and stops on any other`() {
        val target = project.substringAfter("\n  KJBNotify:\n").substringBefore("\n  KJBNotifyTests:")
        assertEquals("Debug, then Release", none + live, hosts(target))
        assertEquals(live, hosts(target.substringAfter("\n      configs:\n        Release:\n", "")))
        assertTrue("\n        KJBHuddleHost: \$(KJB_HUDDLE_HOST)\n" in target)
        fun script(of: String) = of.substringAfter("      - name: Huddle's server\n").substringBefore("esac").lines().filterNot { it.trim().startsWith("#") }
        assertEquals(script(project), script(target))
    }

    private fun hosts(settings: String) = values("KJB_HUDDLE_(?:HOST|DOMAIN)", settings)

    private fun entitlements(settings: String) = values("CODE_SIGN_ENTITLEMENTS", settings)

    private fun links(file: String) = Regex("<string>(.*?)</string>").findAll(File("../iosApp/$file").readText().substringAfter("com.apple.developer.associated-domains").substringBefore("</array>")).map { it.groupValues[1] }.toList()

    private fun values(key: String, settings: String) = Regex("$key: (.*)").findAll(settings).map { it.groupValues[1] }.toList()
}
