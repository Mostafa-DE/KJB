package app.lyrify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The owner's rule for every run on their phone (2026-12-02): the Baseline Profile's journeys (baselineprofile/) send no
 * global input and no media keys. A media key the bench app does not hold goes to the last app that played, the owner's
 * KJB (phone run 7). So the generator's sources hold no shell `input`, no `KEYCODE_MEDIA_*`, no `pressKeyCode` and no
 * media-button broadcast, and Back and Home are pressed only through `press(GlobalKey)` in Journeys.kt, which presses them
 * only while the bench app is in front. Read as text, comments left out, like TestShapeTest reads the device tests.
 */
class ProfileKeysTest {
    @Test
    fun `the profile journeys send no global input or media key`() {
        val found = sources().flatMap { source ->
            val code = codeOf(source.readText())
            BANNED.filter { it.containsMatchIn(code) }.map { "${source.name}: ${it.pattern}" }
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `Back and Home are pressed only by the guarded press`() {
        val found = sources().flatMap { source ->
            val code = codeOf(source.readText()).replace(GUARDED, "")
            BARE_KEYS.findAll(code).map { "${source.name}: ${it.value}" }.toList()
        }
        assertEquals(emptyList<String>(), found)
        assertTrue("press(GlobalKey) is gone from Journeys.kt", sources().any { GUARDED.containsMatchIn(codeOf(it.readText())) })
    }

    @Test
    fun `the scan finds what it bans`() {
        val code = codeOf(
            """
            |// input keyevent in a comment is fine
            |device.executeShellCommand("input keyevent KEYCODE_MEDIA_PAUSE")
            |fun MacrobenchmarkScope.press(key: GlobalKey): Boolean {
            |    device.pressBack()
            |}
            |fun other() { pressHome() }
            """.trimMargin(),
        )
        assertEquals(listOf("""\binput\s+(keyevent|tap|swipe|text|motionevent|draganddrop|press|roll)\b""", "KEYCODE_MEDIA"), BANNED.filter { it.containsMatchIn(code) }.map { it.pattern })
        assertEquals(listOf("pressHome("), BARE_KEYS.findAll(code.replace(GUARDED, "")).map { it.value }.toList())
    }

    private fun sources(): List<File> {
        val dir = File("../baselineprofile/src/main").canonicalFile
        assertTrue("run from the app module: $dir", dir.isDirectory)
        return dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    /** [text] without its `//` and `/* */` comments. */
    private fun codeOf(text: String): String = text.replace(Regex("""/\*[\s\S]*?\*/"""), "").lines().joinToString("\n") { it.substringBefore("//") }

    private companion object {
        val BANNED = listOf(
            Regex("""\binput\s+(keyevent|tap|swipe|text|motionevent|draganddrop|press|roll)\b"""),
            Regex("KEYCODE_MEDIA"),
            Regex("""pressKeyCode"""),
            Regex("""MEDIA_BUTTON"""),
        )

        /** Back or Home pressed directly: the device's, or MacrobenchmarkScope's. */
        val BARE_KEYS = Regex("""\bpress(Back|Home)\(""")

        /** The one function allowed to press them, from its signature to its closing brace at the start of a line. */
        val GUARDED = Regex("""fun MacrobenchmarkScope\.press\(key: GlobalKey\)[\s\S]*?\n}""")
    }
}
