package app.lyrify.ui

import app.lyrify.player.AbPart
import app.lyrify.player.SLEEP_CUSTOM_MINUTES
import app.lyrify.player.SLEEP_CUSTOM_SONGS
import app.lyrify.player.SleepTimer
import app.lyrify.player.Speed
import app.lyrify.player.sleepAfter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode

/** The player's extras as they read: the sleep chip, speeds and semitones, the Custom steppers, the part's chip. */
class PlayerSheetsTest {
    @Test
    fun `the sleep chip shows minutes left, the songs to go, End of song, and the seconds of the fade`() {
        val time = SleepTimer.ByTime(endsAt = 0, minutes = 30)
        assertEquals(SleepShown.Minutes(23), sleepShown(time, leftMs = 22 * 60_000L + 1, playing = true))
        assertEquals(SleepShown.Minutes(1), sleepShown(time, leftMs = 60_000, playing = true))
        assertEquals(SleepShown.Clock(42_000), sleepShown(time, leftMs = 42_000, playing = true))
        // The fade, while playing: seconds, and it says so.
        assertEquals(SleepShown.Clock(8_000, fading = true), sleepShown(time, leftMs = 8_000, playing = true))
        assertEquals(SleepShown.Clock(8_000), sleepShown(time, leftMs = 8_000, playing = false))
        assertEquals(SleepShown.Songs(3), sleepShown(SleepTimer.BySongs(3, 3), leftMs = null, playing = true))
        assertEquals(SleepShown.EndOfSong, sleepShown(SleepTimer.BySongs(3, 1), leftMs = 120_000, playing = true))
        assertEquals(SleepShown.Clock(4_000, fading = true), sleepShown(SleepTimer.BySongs(1, 1), leftMs = 4_000, playing = true))
    }

    /** Sense audit M-17: a folder book's chapter is its file, so its End of chapter is End of song's own timer (sleepAfter(1)). */
    @Test
    fun `in Wren's folder book the sleep timer offers End of chapter and no End of song, ticked once set`() {
        assertTrue(sleepToChapter(sleepAfter(1), folder = true))
        assertTrue(sleepToChapter(SleepTimer.BySongs(1, 1), folder = true))
        assertFalse("Custom 1 song", sleepToChapter(SleepTimer.BySongs(1, 1, custom = true), folder = true))
        assertFalse("3 songs, on its last", sleepToChapter(SleepTimer.BySongs(3, 1), folder = true))
        assertFalse("not a folder book", sleepToChapter(sleepAfter(1), folder = false))
        assertFalse(sleepToChapter(SleepTimer.ByTime(endsAt = 0, minutes = 30), folder = true))
        assertFalse(sleepToChapter(null, folder = true))
        // The sheet's rows are composable lambdas, so they are read from the source (no Robolectric here).
        val sheets = File("src/main/java/app/lyrify/ui/PlayerSheets.kt").readText().replace(Regex("\\s+"), " ")
        val sheet = sheets.substringAfter("private fun SleepSheet(").substringBefore("private fun SleepReadout(")
        assertTrue(sheet.contains("val songs = if (folder) SLEEP_SONGS - 1 else SLEEP_SONGS"))
        assertTrue(sheet.contains("chosen = { timer is SleepTimer.ByChapter || sleepToChapter(timer, folder) }"))
        assertTrue(sheet.contains("onPick = { extras.setSleep(if (folder) sleepAfter(1) else sleepToChapterEnd(now.chapters, ui.positionAt(SystemClock.elapsedRealtime())) ?: sleepAfter(1), ui) }"))
        assertFalse(sheet.contains("SLEEP_SONGS[at]"))
    }

    @Test
    fun `once End of chapter is set in Wren's folder book, the chip, the tile, TalkBack and the sheet all say chapter`() {
        // Composables again: read from the source, with the pure check above.
        val sheets = File("src/main/java/app/lyrify/ui/PlayerSheets.kt").readText().replace(Regex("\\s+"), " ")
        assertTrue(sheets.contains("if (timer != null) SleepReadout(timer, ui, chapter = sleepToChapter(timer, folder))"))
        assertTrue(sheets.contains("stringResource(if (chapter) R.string.sleep_chapter_left else R.string.sleep_song_left)"))
        val words = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerChips.kt").readText().substringAfter("private fun sleepWords(").substringBefore("\n}\n").replace(Regex("\\s+"), " ")
        assertTrue(words.contains("val chapter = sleepToChapter(timer, folder)"))
        assertTrue(words.contains("SleepShown.EndOfSong -> stringResource(if (chapter) Res.string.sleep_end_of_chapter else Res.string.sleep_end_of_song)"))
        assertTrue(words.contains("is SleepShown.Clock -> if (timer is SleepTimer.BySongs) stringResource(if (chapter) Res.string.sleep_chip_end_chapter else Res.string.sleep_chip_end)"))
        assertTrue(words.contains("SleepShown.EndOfSong -> stringResource(if (chapter) Res.string.sleep_chip_end_chapter else Res.string.sleep_chip_end)"))
        val strings = File("src/main/res/values/strings_player.xml").readText()
        assertTrue(">to the end of this chapter<" in strings)
        assertTrue(">Sleep timer, at the end of this chapter<" in File("../shared-ui/src/commonMain/composeResources/values/strings_player.xml").readText())
    }

    @Test
    fun `speeds read as short numbers and semitones with their sign`() {
        assertEquals("1.25", speedNumber(1.25f))
        assertEquals("1", speedNumber(1f))
        assertEquals("0.5", speedNumber(0.5f))
        assertEquals("2", speedNumber(2f))
        assertEquals("1.05", speedNumber(1.05f))
        // Common code has no BigDecimal: every speed, the ones between the steps too, reads as it wrote them.
        for (i in 0..4_000) {
            val speed = i / 1_000f
            assertEquals(BigDecimal(speed.toDouble()).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString(), speedNumber(speed))
        }
        // What the app keeps, whatever it was asked for (Speed.normalised): 0.5 to 2 by 0.05.
        assertEquals(
            (50..200 step 5).map { BigDecimal(it).movePointLeft(2).stripTrailingZeros().toPlainString() },
            (-100..300).map { speedNumber(Speed(it / 100f).normalised().speed) }.distinct(),
        )
        assertEquals("+2", semitonesText(2))
        assertEquals("−3", semitonesText(-3))
        assertEquals("0", semitonesText(0))
        assertNull(chipPitch(Speed(1.25f)))
        assertNull(chipPitch(Speed(1.25f, keepPitch = false)))
        assertEquals("+2", chipPitch(Speed(1f, keepPitch = false, semitones = 2)))
    }

    @Test
    fun `Custom steps minutes by 1 up to 10 and by 5 above, songs by 1, within their ranges`() {
        assertEquals(10, nextCustom(9, up = true, songs = false))
        assertEquals(15, nextCustom(10, up = true, songs = false))
        assertEquals(9, nextCustom(10, up = false, songs = false))
        assertEquals(20, nextCustom(25, up = false, songs = false))
        assertEquals(SLEEP_CUSTOM_MINUTES.first, nextCustom(1, up = false, songs = false))
        assertEquals(SLEEP_CUSTOM_MINUTES.last, nextCustom(180, up = true, songs = false))
        assertEquals(3, nextCustom(2, up = true, songs = true))
        assertEquals(SLEEP_CUSTOM_SONGS.last, nextCustom(30, up = true, songs = true))
        assertEquals(SLEEP_CUSTOM_SONGS.first, nextCustom(1, up = false, songs = true))
    }

    @Test
    fun `the part's chip and handles show only for the song it belongs to`() {
        val part = AbPart("/storage/emulated/0/Music/Harbour Glass/02 Paper Lantern.flac", 30_000, 40_000)
        assertTrue(partShown(part, "/storage/emulated/0/Music/Harbour Glass/02 Paper Lantern.flac"))
        assertFalse(partShown(part, "/storage/emulated/0/Music/Rips/Loose Thread.mp3"))
        assertFalse(partShown(null, "/storage/emulated/0/Music/Rips/Loose Thread.mp3"))
    }
}
