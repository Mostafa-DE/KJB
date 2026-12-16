package app.lyrify.ui

import androidx.compose.foundation.background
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
    fun `a number is written plain`() {
        assertEquals("1234", plainNumber(1_234))
        assertEquals("-5", plainNumber(-5))
    }
}
