package app.lyrify.ui

import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.lyrify.data.LyricsStatus
import app.lyrify.data.recorded
import app.lyrify.lyrics.LocalTrack
import app.lyrify.lyrics.LrcLine
import app.lyrify.settings.LyricsAlign
import app.lyrify.settings.LyricsSettings
import app.lyrify.settings.LyricsSize
import app.lyrify.settings.LyricsWeight
import app.lyrify.settings.PlayerUiSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Lyrics on the player, as pure rules: the side the player remembers, "Aa", the lookup's plain lyrics standing in for a
 * missing file, which editor the "⋯" opens, and a tap on a line. Made-up names and lines only.
 */
class LyricsViewsTest {
    /** Each test ends within this or fails: the follow's tests run suspending scrolls, never holding the build. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(60)

    // The flip and the side remembered

    @Test
    fun `the side shown last and the one-time hint survive a restart`() {
        val flipped = Settings(playerUi = PlayerUiSettings(showLyrics = true, flipHintShown = true))
        val read = SettingsJson.decode(SettingsJson.encode(flipped))!!
        assertEquals(flipped.playerUi, read.playerUi)
        // Opened again on the lyrics, it says nothing; on a first open, on the cover, it says "Tap the cover for lyrics".
        assertFalse(flipHintOnOpen(read.playerUi, book = false))
        assertTrue(flipHintOnOpen(Settings().playerUi, book = false))
        assertFalse(Settings().playerUi.showLyrics)
    }

    // "Aa"

    @Test
    fun `Aa sizes grow from S to XL around M, weights are the prototype's, and centre centres`() {
        val looks = LyricsSize.entries.map { lyricsLook(LyricsSettings(textSize = it)).scale }
        assertEquals(looks.sorted(), looks)
        assertEquals(looks.size, looks.distinct().size)
        assertEquals(1f, lyricsLook(LyricsSettings(textSize = LyricsSize.M)).scale)

        val bold = lyricsLook(LyricsSettings(textWeight = LyricsWeight.BOLD))
        val regular = lyricsLook(LyricsSettings(textWeight = LyricsWeight.REGULAR))
        // The line playing stands out by its size and colour; every timed line has one weight (the prototype's --lw),
        // plain lyrics a lighter one (--lw2): 650 and 560 bold, 440 and 400 regular.
        assertEquals(FontWeight(650), bold.current)
        assertEquals(FontWeight(650), bold.other)
        assertEquals(FontWeight(560), bold.plain)
        assertEquals(FontWeight(440), regular.current)
        assertEquals(FontWeight(440), regular.other)
        assertEquals(FontWeight.Normal, regular.plain)

        assertEquals(TextAlign.Start, lyricsLook(LyricsSettings(textAlign = LyricsAlign.LEFT)).align)
        assertEquals(TextAlign.Center, lyricsLook(LyricsSettings(textAlign = LyricsAlign.CENTRE)).align)
    }

    @Test
    fun `the Aa choices are remembered, each on its own`() {
        val chosen = Settings(lyrics = LyricsSettings(showWhenLocked = true, textSize = LyricsSize.XL, textWeight = LyricsWeight.REGULAR, textAlign = LyricsAlign.CENTRE))
        assertEquals(chosen.lyrics, SettingsJson.decode(SettingsJson.encode(chosen))!!.lyrics)
        // One unknown choice reads as its default; the others stay.
        val text = SettingsJson.encode(chosen).replace("\"XL\"", "\"XXL\"")
        assertEquals(chosen.lyrics.copy(textSize = LyricsSize.M), SettingsJson.decode(text)!!.lyrics)
    }

    // Plain lyrics without a file

    private val track = LocalTrack("/storage/emulated/0/Music/Harbour Lights.mp3", "Harbour Lights", "Tin Roof Choir", null, 200_000)

    @Test
    fun `a song with plain lyrics on LRCLIB shows them, fetched by its record`() {
        assertEquals(7L, plainRecord(recorded(null, track, LyricsStatus.PLAIN_ONLY, 7, 1)))
        assertNull(plainRecord(recorded(null, track, LyricsStatus.PLAIN_ONLY, null, 1)))
        assertNull(plainRecord(recorded(null, track, LyricsStatus.NOT_FOUND, 7, 1)))
        assertNull(plainRecord(recorded(null, track, LyricsStatus.SYNCED, 7, 1)))
        assertNull(plainRecord(null))
        assertEquals(listOf("Paper lanterns rise", "Over the harbour glass"), plainLines("\uFEFF[ar:Tin Roof Choir]\n Paper lanterns rise \n\n\nOver the harbour glass\n"))
        assertEquals(emptyList<String>(), plainLines(" \n\n"))
    }

    @Test
    fun `a song whose own tags hold its plain lyrics shows them, read from its file`() = kotlinx.coroutines.test.runTest {
        val own = recorded(null, track, LyricsStatus.PLAIN_ONLY, null, 1, durationMatched = true, plainInTags = true)
        assertTrue(plainInTags(own))
        assertFalse(plainInTags(recorded(null, track, LyricsStatus.PLAIN_ONLY, 7, 1)))
        assertFalse(plainInTags(null))

        val shown = songLyrics(track.path, own, book = false, lrc = { null }, plain = { error("LRCLIB is not asked") }, tags = { "Paper lanterns rise\n\nOver the harbour glass" })
        assertEquals(PanelLyrics.Plain(listOf("Paper lanterns rise", "Over the harbour glass")), shown)
        // A file of its own wins, as it does over LRCLIB's.
        assertEquals(PanelLyrics.Synced(listOf(LrcLine(1_000, "Lit"))), songLyrics(track.path, own, false, lrc = { "[00:01.00]Lit" }, plain = { null }, tags = { "Not shown" }))
        assertEquals(SyncMode.MAKE, editorLyrics(track.path, own, false, lrc = { null }, plain = { null }, tags = { "Paper lanterns rise" })?.mode)
        assertEquals(LyricsShare.PLAIN, lyricsShare(null, own))
    }

    // The editor the "⋯" opens

    @Test
    fun `synced lyrics offer Edit timing, plain ones Make synced, and no lyrics neither`() {
        assertEquals(SyncAction.EDIT, syncAction(PanelLyrics.Synced(listOf(LrcLine(1_000, "Paper lanterns rise")))))
        assertEquals(SyncAction.MAKE, syncAction(PanelLyrics.Plain(listOf("Paper lanterns rise"))))
        assertNull(syncAction(PanelLyrics.Finding))
        assertNull(syncAction(PanelLyrics.None))
        assertNull(syncAction(null))
    }

    // A tap on a line

    @Test
    fun `a tap on a line goes to its start, and plays when the song was paused`() {
        val line = LrcLine(64_250, "Over the harbour glass")
        assertEquals(LineTap(64_250, play = true), lineTap(line, playing = false))
        assertEquals(LineTap(64_250, play = false), lineTap(line, playing = true))
    }

    // Following the song (no reflow: one style for every line, colour only, a smooth scroll to a fixed anchor)

    @Test
    fun `the line playing has the same size, line height and weight as every other line, whatever the Aa choices`() {
        val bases = listOf(PanelLine, FullLine, LockLine)
        LyricsSize.entries.forEach { size ->
            LyricsWeight.entries.forEach { weight ->
                val look = lyricsLook(LyricsSettings(textSize = size, textWeight = weight))
                bases.forEach { base -> assertEquals(look.style(base, playing = false), look.style(base, playing = true)) }
            }
        }
    }

    @Test
    fun `the lines follow the song until the user scrolls, then wait 3,5 s, and a tap on a line follows again at once`() {
        val follow = LyricsFollow()
        assertTrue(follow.follows(now = 0))
        assertEquals(0L, follow.waitMs(now = 0))
        val touched = follow.touched(now = 10_000)
        assertFalse(touched.follows(now = 10_000))
        assertFalse(touched.follows(now = 13_499))
        assertEquals(1_000L, touched.waitMs(now = 12_500))
        assertTrue(touched.follows(now = 13_500))
        assertTrue(touched.tapped().follows(now = 10_001))
    }

    @Test
    fun `the line playing scrolls until its middle sits at the anchor, from where it is or from its row when off screen`() {
        // A row 100 px tall in a 2000 px list, anchored at 38 percent, has its top at 710 px once in place.
        assertEquals(-10, followDelta(itemTop = 700, itemSize = 100, viewport = 2000, anchor = 0.38f))
        assertEquals(0, followDelta(itemTop = 710, itemSize = 100, viewport = 2000, anchor = 0.38f))
        assertEquals(290, followDelta(itemTop = 1000, itemSize = 100, viewport = 2000, anchor = 0.38f))
        // Off screen: the row's top lands below the top padding at the anchor.
        assertEquals(48 - 760, followOffset(padTop = 48, viewport = 2000, anchor = 0.38f))
    }

    // Review M2: lines sharing a time, a seek or a finger during the pause, a line scrolled to from off screen

    private val tied = listOf(LrcLine(1_000, "Paper lanterns rise"), LrcLine(5_000, "Over the harbour glass"), LrcLine(5_000, "Sobre el vidrio del puerto"), LrcLine(9_000, "Tin roof choir"))

    @Test
    fun `lines that share a time are current together, the first of them leading, and none of them counts as sung before its time`() {
        assertEquals(1, currentLine(tied, 6_000))
        assertEquals(LineState.PAST, lineState(tied, at = 1, index = 0))
        assertEquals(LineState.NOW, lineState(tied, at = 1, index = 1))
        assertEquals(LineState.NOW, lineState(tied, at = 1, index = 2))
        assertEquals(LineState.NEXT, lineState(tied, at = 1, index = 3))
        assertEquals(LineState.NEXT, lineState(tied, at = -1, index = 0))
        assertEquals(3, currentLine(tied, 9_000))
    }

    @Test
    fun `a seek or a jump to another line ends the pause at once, the song moving on to the next line does not`() {
        val paused = LyricsFollow().touched(now = 10_000)
        assertFalse(paused.moved(from = 4, to = 5).follows(now = 10_500))
        assertFalse(paused.moved(from = 4, to = 4).follows(now = 10_500))
        assertTrue(paused.moved(from = 4, to = 12).follows(now = 10_500))
        assertTrue(paused.moved(from = 4, to = 2).follows(now = 10_500))
    }

    @Test
    fun `the line playing is the accent, darker on light, and the lines to come are clearly dimmer than it`() {
        listOf(Triple(LightColors, LightBrandColors, false), Triple(DarkColors, DarkBrandColors, true)).forEach { (scheme, brand, dark) ->
            val tones = lyricTones(scheme, brand, dark)
            // The orange of the song playing's title: the token itself on dark, the token darkened toward its own ink on light.
            if (dark) assertEquals(brand.highlight, tones.now) else assertNotEquals(brand.highlight, tones.now)
            assertEquals(scheme.outline, tones.past)
            listOf(scheme.background, scheme.surfaceContainerLow).forEach { under ->
                val now = contrast(tones.now, under)
                val next = contrast(tones.next.compositeOver(under), under)
                assertTrue("now $now", now >= 4.5f)
                assertTrue("next $next", next >= 3f)
                // Lit apart by its lightness too, not by its hue alone.
                assertTrue("now $now, next $next", now / next >= 1.3f)
            }
        }
    }

    @Test
    fun `the line playing is lit whole, in one colour, its word times never shown`() {
        val tones = LineTones(now = Color.White, past = Color.Gray, next = Color.DarkGray)
        assertEquals("Paper lanterns rise", shownLine("<00:01.00>Paper <00:01.52>lanterns <00:02.10>rise"))
        assertEquals("Over the harbour glass", shownLine("Over the harbour glass"))
        assertEquals("Tin roof", shownLine("<1:02.3>Tin <1:02:45>roof<1:03.00>"))
        // One colour for the whole line, whatever its words' times say.
        assertEquals(Color.White, lineColor(LineState.NOW, tones))
        assertEquals(Color.Gray, lineColor(LineState.PAST, tones))
        assertEquals(Color.DarkGray, lineColor(LineState.NEXT, tones))
    }

    @Test
    fun `a finger resting on the lines stops the follow from its touch, however long it stays, and the wait starts when it lifts`() {
        val follow = LyricsFollow()
        assertTrue(follow.follows(now = 0))
        // Down, not moving: no follow, however long.
        val down = follow.down(now = 1_000)
        assertFalse(down.follows(now = 1_000))
        assertFalse(down.follows(now = 60_000))
        // Up: the 3.5 s wait starts then.
        val up = down.up(now = 61_000)
        assertFalse(up.follows(now = 64_499))
        assertTrue(up.follows(now = 64_500))
        // A tap on a line while held follows at once once the finger is up, as a tap's own down and up do.
        assertTrue(down.up(now = 2_000).tapped().follows(now = 2_001))
    }

    @Test
    fun `a seek under a finger that went on to select words is spent by the wait after the selection, never by the next lift`() {
        // Grok, u5fix round 2: the seek's mark outlived the selection, so the next touch's lift followed at once.
        val after = LyricsFollow().down(now = 0).jump().touched(now = 1_000)
        val next = after.down(now = 10_000).up(now = 11_000)
        assertFalse(next.follows(now = 11_001))
        assertTrue(next.follows(now = 14_500))
    }

    @Test
    fun `a line off screen is glided to as the lines follow again after a scroll, jumped to after a seek, and lands on screen either way`() = kotlinx.coroutines.runBlocking {
        // 2000 px list, 48 px top padding, anchored at 38%: the row's top lands at 760 px, where it is on screen whatever
        // its height; it must end with its top at 610 px, by one smooth move. No other line's height is taken for its own
        // (Grok P2: a wrapped line taller than the list, laid out first, put a short line playing above the list).
        // Back to the song after the user scrolled it off screen: a glide there, never a cut (council u5, round 2).
        val back = FakeLines()
        followLine(back, at = 30, padTop = 48, viewport = 2_000, anchor = 0.38f, smooth = true, seek = false)
        assertEquals(listOf("jump 30 ${followOffset(48, 2_000, 0.38f)} smooth", "by ${760 - 610} smooth"), back.calls)
        // A seek far off: there at once.
        val seek = FakeLines()
        followLine(seek, at = 30, padTop = 48, viewport = 2_000, anchor = 0.38f, smooth = true, seek = true)
        assertEquals(listOf("jump 30 ${followOffset(48, 2_000, 0.38f)} at once", "by ${760 - 610} smooth"), seek.calls)
        // Already laid out, a seek too (a tap on a line): one smooth move by what is left.
        listOf(true, false).forEach { jumped ->
            val near = FakeLines(visible = mapOf(5 to (700 to 100)))
            followLine(near, at = 5, padTop = 48, viewport = 2_000, anchor = 0.38f, smooth = true, seek = jumped)
            assertEquals(listOf("by -10 smooth"), near.calls)
        }
    }

    @Test
    fun `before the first line the lines go back to their start, at once when the song starts again, gliding after a scroll`() = kotlinx.coroutines.runBlocking {
        // Repeat one, or Previous in the song: back before its first line while the list still shows its last ones. A glide
        // back through every line was a long rewind (council u5, round 2).
        val again = FakeLines(visible = mapOf(40 to (700 to 100)))
        followLine(again, at = -1, padTop = 48, viewport = 2_000, anchor = 0.38f, smooth = true, seek = true)
        assertEquals(listOf("jump 0 0 at once"), again.calls)
        // Scrolled away before the first line was sung: back at the end of the wait, gently.
        val back = FakeLines(visible = mapOf(12 to (700 to 100)))
        followLine(back, at = -1, padTop = 48, viewport = 2_000, anchor = 0.38f, smooth = true, seek = false)
        assertEquals(listOf("jump 0 0 smooth"), back.calls)
    }

    /**
     * The list as followLine sees it, 2000 px tall under a 48 px top padding: a line not laid out is, 300 px tall, once a
     * jump lands any of it in the list (its top [padTop] less the jump's offset).
     */
    private class FakeLines(visible: Map<Int, Pair<Int, Int>> = emptyMap()) : LineList {
        val calls = mutableListOf<String>()
        private val laid = visible.toMutableMap()

        override fun laidOut(index: Int): Pair<Int, Int>? = laid[index]

        override suspend fun jumpTo(index: Int, offset: Int, smooth: Boolean) {
            calls += "jump $index $offset ${if (smooth) "smooth" else "at once"}"
            val top = 48 - offset
            if (top in -299 until 2_000) laid[index] = top to 300
        }

        override suspend fun moveBy(px: Int, smooth: Boolean) {
            calls += "by $px ${if (smooth) "smooth" else "at once"}"
        }
    }

    // A song's lines giving way to the next song's (CR5): an old place is no place in the new lines.

    @Test
    fun `the next song's lines arriving with fewer lines than the old line's place are a jump, never the old place read in them`() {
        fun lines(count: Int, step: Long) = (0 until count).map { LrcLine(it * step, "Line $it") }
        val long = lines(50, step = 4_000)
        val short = lines(20, step = 10_000)
        val paused = LyricsFollow().touched(now = 10_000)
        // The next song began at 2:40 (a queue or a book resumed there): the old song's lines, still shown until the new
        // ones are read, had their line 40 lit; the new ones light their line 16. The old 40 read in the new 20 lines was
        // an IndexOutOfBoundsException.
        val after = runCatching { followed(paused, from = LinePlace(long, 40), to = 16, lines = short) }
        assertTrue("the old place read in the new lines: ${after.exceptionOrNull()}", after.isSuccess)
        // Another song's lines are a jump: the pause ends at once, and under a finger they follow as it lifts.
        assertTrue(after.getOrThrow().follows(now = 10_500))
        val held = followed(LyricsFollow().down(now = 1_000), from = LinePlace(long, 40), to = 16, lines = short)
        assertFalse(held.follows(now = 60_000))
        assertTrue(held.up(now = 61_000).follows(now = 61_000))
        // In the same lines nothing changes: on to the next line the pause goes on, a seek ends it.
        assertFalse(followed(paused, from = LinePlace(long, 4), to = 5, lines = long).follows(now = 10_500))
        assertTrue(followed(paused, from = LinePlace(long, 4), to = 12, lines = long).follows(now = 10_500))
        assertFalse(followed(paused, from = LinePlace(long, 49), to = 49, lines = long).follows(now = 10_500))
    }

    @Test
    fun `a jump of the song while a finger rests on the lines keeps them still, and they follow as it lifts`() {
        val down = LyricsFollow().down(now = 1_000)
        val jumped = down.moved(from = 4, to = 12)
        // However long the finger stays, the lines stay with it.
        assertFalse(jumped.follows(now = 1_001))
        assertFalse(jumped.follows(now = 60_000))
        // The song went elsewhere meanwhile: they follow as the finger lifts, without the wait.
        assertTrue(jumped.up(now = 61_000).follows(now = 61_000))
        // On to the next line, the lift starts the wait as before.
        assertFalse(down.moved(from = 4, to = 5).up(now = 2_000).follows(now = 2_001))
        assertTrue(down.moved(from = 4, to = 5).up(now = 2_000).follows(now = 2_000 + LEAVE_ALONE_MS))
    }

    @Test
    fun `a tap on a line seeks only as the one finger on the lines, never one that stops a scroll or a fling`() {
        assertTrue(lineTapSeeks(fingers = 1, scrolling = false))
        // Another finger already on the lines, scrolling them or not.
        assertFalse(lineTapSeeks(fingers = 2, scrolling = false))
        assertFalse(lineTapSeeks(fingers = 2, scrolling = true))
        // The lines still moving from a scroll or a fling: the touch stops them, and seeks nowhere.
        assertFalse(lineTapSeeks(fingers = 1, scrolling = true))
    }

    @Test
    fun `in every lyrics view the first and last lines rest clear of the faded edges, even in a short list`() {
        // The smallest flip area the prototype plans for is 200 dp tall.
        val shortest = 200f
        listOf(PanelFrame, FullFrame, LockFrame).forEach { frame ->
            assertTrue(frame.top * shortest >= LYRICS_FADE.value)
            assertTrue(frame.bottom * shortest >= LYRICS_FADE.value)
            // The anchor sits below the top fade, so the line playing is never faded.
            assertTrue(frame.anchor * shortest > LYRICS_FADE.value)
        }
    }

    // Quote and Copy all lyrics (the lyrics' own text menu, item 123)

    @Test
    fun `a quote is the words selected, each line trimmed, one blank line at most between verses and none at the ends`() {
        val selected = "  Paper lanterns over the bay  \n\n\n  we counted every one \n\n"
        assertEquals("Paper lanterns over the bay\n\nwe counted every one", quoteOf(selected))
        // Part of a line is quoted as it was selected.
        assertEquals("lanterns over", quoteOf("lanterns over "))
        // Right-to-left words keep their order and marks.
        assertEquals("\u0645\u0631\u062D\u0628\u0627 \u064A\u0627 \u0635\u062F\u064A\u0642\u064A", quoteOf(" \u0645\u0631\u062D\u0628\u0627 \u064A\u0627 \u0635\u062F\u064A\u0642\u064A\n"))
    }

    @Test
    fun `a selection of only spaces and line breaks is no quote`() {
        assertNull(quoteOf(""))
        assertNull(quoteOf(" \n \n\t"))
    }

    @Test
    fun `a short quote is drawn large on the card and a long one smaller, never below the smallest size`() {
        val line = "Paper lanterns over the bay"
        val sizes = listOf(line, List(3) { line }.joinToString("\n"), List(8) { line }.joinToString("\n"), List(40) { line }.joinToString("\n")).map(::quoteSize)
        assertEquals(sizes.sortedDescending(), sizes)
        assertTrue(sizes.first() > sizes.last())
        assertEquals(QUOTE_LARGEST_SP, quoteSize(line))
        assertEquals(QUOTE_SMALLEST_SP, quoteSize(List(40) { line }.joinToString("\n")))
        // Many short lines count as more than their letters: each line break takes a line of the card.
        assertTrue(quoteSize(List(6) { "oh" }.joinToString("\n")) < quoteSize("oh ".repeat(6).trim()))
    }

    @Test
    fun `your phone's translator is offered for selected lyrics, as KJB's manifest lets it see the apps that process text`() {
        // Since Android 11 the text menu lists only the PROCESS_TEXT apps KJB can see (package visibility).
        val intents = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml")).getElementsByTagName("queries").let { queries ->
            (0 until queries.length).flatMap { q -> (queries.item(q) as Element).getElementsByTagName("intent").let { found -> (0 until found.length).map { found.item(it) as Element } } }
        }
        val processText = intents.filter { intent -> (intent.getElementsByTagName("action").item(0) as Element?)?.getAttribute("android:name") == Intent.ACTION_PROCESS_TEXT }
        assertEquals(listOf("text/plain"), processText.map { (it.getElementsByTagName("data").item(0) as Element?)?.getAttribute("android:mimeType") })
    }
}
