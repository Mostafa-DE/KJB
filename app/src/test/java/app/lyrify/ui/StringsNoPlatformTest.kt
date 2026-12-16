package app.lyrify.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What a string both phones show may hold (:shared-ui's composeResources): no phone's own name and no em-dash, and only
 * the marks compose resources reads as Android does. It fills in %1$s alone, so a number comes as text ([plainNumber]);
 * a %d, a bare %s, a %% or a \' would show as it is written.
 */
class StringsNoPlatformTest {
    @Test
    fun `no shared string names a phone, has an em-dash, or a mark compose resources leaves as it is`() {
        val files = File("../shared-ui/src").walkTopDown().filter { it.isFile && it.parentFile.name.startsWith("values") && it.extension == "xml" }.toList()
        assertTrue("run from the app module: ${files.size}", files.isNotEmpty())
        assertEquals(emptyList<String>(), files.flatMap { file -> banned(file.readText()).map { "${file.name}: $it" } })
    }

    @Test
    fun `the scan finds what it bans`() {
        val bad = listOf("Android asks once.", "On your iPhone", "Needs iOS 18", "Wren \u2014 Auk", "%1\$d of %2\$s", "%d songs", "%s", "100%%", "%1\$+d", "can\\'t", "\\@Wren", "Say \\\"hi\\\"")
        bad.forEach { assertTrue(it, banned("<string name=\"wren\">$it</string>").isNotEmpty()) }
        assertEquals(emptyList<String>(), banned("<!-- iPhone \u2014 %d --><string name=\"wren\">It can't: %1\$s of %2\$s, 5%.\\n\\u2026</string>"))
    }

    private fun banned(xml: String): List<String> = BANNED.findAll(xml.replace(Regex("<!--[\\s\\S]*?-->"), "")).map { it.value }.toList()

    private companion object {
        val BANNED = Regex("""\b(?:Android|iPhone|iOS)\b|\u2014|%(?!\d+[$]s)(?:%|[\d$+,.(#-]*[a-zA-Z])|\\(?![nt\\]|u[0-9a-fA-F]{4})""")
    }
}
