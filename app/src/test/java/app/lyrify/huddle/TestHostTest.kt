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
    fun `the release build has the live ones`() = assertEquals(live, File("build/reports/huddle-host-release.txt").readLines())

    @Test
    fun `the iPhone build its launch tests start has none either`() {
        for (key in listOf("Host", "Domain")) assertTrue("Info.plist takes the build's $key", "\n        KJBHuddle$key: \$(KJB_HUDDLE_${key.uppercase()})\n" in project)
        assertEquals(none, hosts(settings.substringBefore("\n      configs:\n")))
        assertEquals("Debug names no other", emptyList<String>(), hosts(configs.substringBefore("        Release:\n")))
        assertFalse("the scheme tests Debug", "config: Release" in project)
        assertFalse("no link file asked for", live.any { it in File("../iosApp/KJBDebug.entitlements").readText() })
    }

    @Test
    fun `the iPhone build that ships has the live ones`() {
        assertEquals(live, hosts(configs.substringAfter("        Release:\n", "")))
        val archive = File("../.github/workflows/ios.yml").readText().substringAfter("xcodebuild archive ").substringBefore("-archivePath")
        assertTrue("ios.yml archives Release", " -configuration Release " in archive)
    }

    private fun hosts(settings: String) = Regex("KJB_HUDDLE_(?:HOST|DOMAIN): (.*)").findAll(settings).map { it.groupValues[1] }.toList()
}
