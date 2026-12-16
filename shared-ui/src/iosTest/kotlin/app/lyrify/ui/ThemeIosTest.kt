package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.FontLoadResult
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.ThemeChoice
import platform.Foundation.NSLocale
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSProcessInfoPowerStateDidChangeNotification
import platform.UIKit.UIAccessibilityDarkerSystemColorsStatusDidChangeNotification
import platform.UIKit.UIAccessibilityReduceMotionStatusDidChangeNotification
import platform.UIKit.UIAccessibilityReduceTransparencyStatusDidChangeNotification
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** KJB's theme on the iPhone: its colours, and its own fonts from the first frame (lyrify-bench handoff/ios/u-plan.md, U1b). */
@OptIn(ExperimentalTestApi::class)
class ThemeIosTest {
    @Test
    fun `a word is drawn in KJB's colours in dark and in light`() = runComposeUiTest {
        var display by mutableStateOf(DisplaySettings(theme = ThemeChoice.DARK))
        setContent {
            LyrifyTheme(display) {
                Text("Wren", Modifier.background(MaterialTheme.colorScheme.background), MaterialTheme.colorScheme.onBackground, style = display(44, 48))
            }
        }
        listOf(ThemeChoice.DARK to DarkColors, ThemeChoice.LIGHT to LightColors).forEach { (theme, colors) ->
            display = DisplaySettings(theme = theme)
            waitForIdle()
            val pixels = onNodeWithText("Wren").captureToImage().toPixelMap()
            val drawn = (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y].toArgb() } }.toSet()
            assertTrue(colors.background.toArgb() in drawn, "$theme's background")
            assertTrue(colors.onBackground.toArgb() in drawn, "$theme's words")
        }
    }

    @Test
    fun `both fonts are KJB's own at once and never the phone's first`() = runComposeUiTest {
        val found = mutableListOf<String>()
        val widths = mutableMapOf<FontFamily, MutableSet<Int>>()
        setContent {
            val resolver = LocalFontFamilyResolver.current
            LyrifyTheme {
                listOf(BodyFont, displayFont(28), FontFamily.Default).forEach { family ->
                    // The value as it is in the first composition: a font still loading would give the phone's.
                    val face = (resolver.resolve(family, FontWeight(600)).value as FontLoadResult).typeface!!
                    found += "${face.familyName} ${face.variations?.firstOrNull { it.tag == "wght" }?.value}"
                    Text("Hamburgefonstiv", fontFamily = family, fontWeight = FontWeight(600), onTextLayout = { widths.getOrPut(family) { mutableSetOf() } += it.size.width })
                }
            }
        }
        waitForIdle()
        assertEquals(listOf("Roboto Flex 600.0", "Bricolage Grotesque 600.0"), found.take(2))
        // Each word is laid out in one width only, and not the phone's font's.
        assertEquals(listOf(1, 1, 1), widths.values.map { it.size })
        assertNotEquals(widths.getValue(FontFamily.Default), widths.getValue(BodyFont))
        assertNotEquals(widths.getValue(FontFamily.Default), widths.getValue(displayFont(28)))
    }

    @Test
    fun `every weight is a face of its own and the display font's optical size follows its size`() = runComposeUiTest {
        val found = mutableListOf<String>()
        setContent {
            val resolver = LocalFontFamilyResolver.current
            LyrifyTheme {
                listOf(BodyFont, displayFont(28), displayFont(44)).forEach { family ->
                    WEIGHTS.forEach { weight ->
                        val face = (resolver.resolve(family, FontWeight(weight)).value as FontLoadResult).typeface!!
                        val axes = face.variations.orEmpty().associate { it.tag to it.value }
                        found += "${face.familyName} ${axes["wght"]}" + if (family == BodyFont) "" else " opsz ${axes["opsz"]}"
                    }
                }
            }
        }
        waitForIdle()
        assertEquals(WEIGHTS.map { "Roboto Flex $it.0" } + listOf(28, 44).flatMap { size -> WEIGHTS.map { "Bricolage Grotesque $it.0 opsz $size.0" } }, found)
    }

    @Test
    fun `a phone setting is read again as soon as the phone says it changed with KJB still open`() = runComposeUiTest {
        var on = false
        setContent { BasicText("on ${phoneSetting(onPhoneChange(*CHANGES)) { on }}") }
        CHANGES.forEach { name ->
            on = !on
            NSNotificationCenter.defaultCenter.postNotificationName(name, null)
            waitForIdle()
            onNodeWithText("on $on").assertExists("after $name")
        }
    }

    @Test
    fun `once the screen is gone the phone's changes are no longer heard`() = runComposeUiTest {
        var reads = 0
        var shown by mutableStateOf(true)
        setContent { if (shown) BasicText("on ${phoneSetting(onPhoneChange(*CHANGES)) { reads++ < 0 }}") }
        waitForIdle()
        shown = false
        waitForIdle()
        val gone = reads
        CHANGES.forEach { NSNotificationCenter.defaultCenter.postNotificationName(it, null) }
        waitForIdle()
        assertEquals(gone, reads)
    }

    /** Through the real actuals: Reduce Motion for the motion, the other three for the glass, each heard once and let go. */
    @Test
    fun `the theme listens for each of the phone's four settings while it is shown and for none once it is gone`() = runComposeUiTest {
        var shown by mutableStateOf(false)
        setContent { if (shown) LyrifyTheme { BasicText("Wren") } }
        waitForIdle()
        val before = listeners()
        shown = true
        waitForIdle()
        val open = listeners()
        val seen = NSNotificationCenter.defaultCenter.debugDescription().orEmpty().lines().let { it.take(3) + it.filter { line -> CHANGES.any { name -> name.orEmpty() in line } } }
        shown = false
        waitForIdle()
        assertEquals(CHANGES.associateWith { 1 }, CHANGES.associateWith { open.getValue(it) - before.getValue(it) }, "$before then $open; the center listed ${seen.joinToString(" | ")}")
        assertEquals(before, listeners())
    }

    @Test
    fun `a missing name hears nothing`() = runComposeUiTest {
        var heard = 0
        val stop = onPhoneChange(null).invoke { heard++ }
        NSNotificationCenter.defaultCenter.postNotificationName("Wren", null)
        waitForIdle()
        stop()
        assertEquals(0, heard)
    }

    @Test
    fun `a number is written plain`() {
        assertEquals("1234", plainNumber(1_234))
        assertEquals("-5", plainNumber(-5))
    }

    /** As StringsParityTest locks Android's %d: the locale's own digits, never grouped, and an ASCII minus. */
    @Test
    fun `a number is written as Android writes it in English and Arabic and Swedish`() {
        val written = listOf("en_US", "ar_EG", "sv_SE").associateWith { id -> listOf(1_234L, -5L).map { plainNumber(it, NSLocale(localeIdentifier = id)) } }
        val expected = mapOf("en_US" to listOf("1234", "-5"), "ar_EG" to listOf("\u0661\u0662\u0663\u0664", "-\u0665"), "sv_SE" to listOf("1234", "-5"))
        assertEquals(expected, written, written.mapValues { (_, numbers) -> numbers.map { number -> number.map { it.code.toString(16) } } }.toString())
    }

    /** The app's observers of each of [CHANGES]: NSNotificationCenter's debugDescription has a "Name, Object, Observer, Options" line for each. */
    private fun listeners(): Map<String?, Int> {
        val lines = NSNotificationCenter.defaultCenter.debugDescription().orEmpty().lines()
        return CHANGES.associateWith { name -> lines.count { it.substringBefore(',').trim() == name } }
    }

    private companion object {
        val WEIGHTS = listOf(400, 500, 600, 650, 700)

        /** What the theme listens for: Reduce Motion, Reduce Transparency, Increase Contrast and Low Power Mode. */
        val CHANGES = arrayOf(
            UIAccessibilityReduceMotionStatusDidChangeNotification,
            UIAccessibilityReduceTransparencyStatusDidChangeNotification,
            UIAccessibilityDarkerSystemColorsStatusDidChangeNotification,
            NSProcessInfoPowerStateDidChangeNotification,
        )
    }
}
