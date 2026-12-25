package app.lyrify.ui

import android.content.Intent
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Lyrics on the player, as pure rules: the side the player remembers, "Aa", the lookup's plain lyrics standing in for a
 * missing file, and which editor the "⋯" opens. Made-up names and lines only.
 */
class LyricsViewsTest {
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

    // The lines, the lock screen's too (the rest of their rules: shared-ui's LyricsLinesTest)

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

    // The lyrics' own text menu (item 123)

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
