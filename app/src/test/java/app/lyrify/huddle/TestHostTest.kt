package app.lyrify.huddle

import app.lyrify.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Test builds use an unreachable server, only what ships the live one (app/build.gradle.kts, iosApp/project.yml). Reads the names, starts nothing. */
class TestHostTest {
    private val project = File("../iosApp/project.yml").readText()
    private val settings = project.substringAfter("\n    settings:\n").substringBefore("\n  KJBUITests:")

    @Test
    fun `the build under test has no Huddle server`() = assertEquals("huddle.invalid", BuildConfig.HUDDLE_HOST)

    @Test
    fun `the iPhone build its launch tests start has none either`() {
        assertTrue("Info.plist takes the build's", "\n        KJBHuddleHost: \$(KJB_HUDDLE_HOST)\n" in project)
        assertEquals(listOf("huddle.invalid"), hosts(settings.substringBefore("\n      configs:\n")))
        assertFalse("the scheme tests Debug", "config: Release" in project)
    }

    @Test
    fun `the iPhone build that ships has the live one`() {
        val configs = settings.substringAfter("\n      configs:\n", "")
        assertEquals("Release alone", listOf("        Release:"), configs.lines().filter { it.startsWith("        ") && !it.startsWith("         ") })
        assertEquals(listOf("kjb-huddle.up.railway.app"), hosts(configs))
        val archive = File("../.github/workflows/ios.yml").readText().substringAfter("xcodebuild archive ").substringBefore("\n\n")
        assertTrue("ios.yml archives Release", " -configuration Release " in archive.lines().take(4).joinToString(" "))
    }

    private fun hosts(settings: String) = Regex("KJB_HUDDLE_HOST: (.*)").findAll(settings).map { it.groupValues[1] }.toList()
}
