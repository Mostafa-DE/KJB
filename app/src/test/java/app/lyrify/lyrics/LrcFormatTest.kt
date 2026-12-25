package app.lyrify.lyrics

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcFormatTest {
    private val threeMinutes = 180_000L

    private fun ready(synced: String, durationMs: Long = threeMinutes): String {
        val result = LrcFormat.convert(synced, durationMs)
        assertTrue("expected Ready, got $result", result is Conversion.Ready)
        return (result as Conversion.Ready).text
    }

    // LRCLIB parsing

    @Test
    fun `centiseconds become milliseconds`() {
        assertEquals(listOf(LrcLine(17_130, "I feel")), LrcFormat.parseLrclib("[00:17.13] I feel"))
    }

    @Test
    fun `tenths and milliseconds are read as written`() {
        assertEquals(LrcLine(1_500, "a"), LrcFormat.parseLrclib("[00:01.5]a").single())
        assertEquals(LrcLine(1_234, "a"), LrcFormat.parseLrclib("[00:01.234]a").single())
    }

    @Test
    fun `a timestamp without a fraction is whole seconds`() {
        assertEquals(LrcLine(65_000, "a"), LrcFormat.parseLrclib("[01:05]a").single())
    }

    @Test
    fun `several timestamps on one line become separate lines`() {
        assertEquals(
            listOf(LrcLine(12_000, "Chorus"), LrcLine(90_500, "Chorus")),
            LrcFormat.parseLrclib("[00:12.00][01:30.50]Chorus"),
        )
    }

    @Test
    fun `a timestamp is read only from digits that make a number, Arabic ones too`() {
        assertEquals(listOf(LrcLine(65_500, "a")), LrcFormat.parseLrclib("[٠١:٠٥.٥]a"))
        // A mathematical zero: a digit to a regex, in two characters that make no number.
        val zero = "\uD835\uDFCE"
        val longest = "[${zero.repeat(4)}:${zero.repeat(2)}.${zero.repeat(3)}]"
        assertEquals(
            listOf(LrcLine(1_000, "a"), LrcLine(2_000, "b"), LrcLine(3_000, "c")),
            LrcFormat.parseLrclib("[0:$zero]untimed\n[00:01.00][0:$zero]a\n[00:0$zero.5][00:02.00]b\n[00:03.00]${longest}c"),
        )
    }

    @Test
    fun `lines are sorted by time, keeping the order of equal times`() {
        val text = "[00:30.00]c\n[00:10.00]a\n[00:20.00]b1\n[00:20.00]b2"
        assertEquals(
            listOf(LrcLine(10_000, "a"), LrcLine(20_000, "b1"), LrcLine(20_000, "b2"), LrcLine(30_000, "c")),
            LrcFormat.parseLrclib(text),
        )
    }

    @Test
    fun `metadata tags and untimed text are dropped`() {
        val text = "[ar:Quillmere]\n[ti:Vael]\n[offset:+200]\n[length: 04:36]\nplain words\n[00:01.00]a"
        assertEquals(listOf(LrcLine(1_000, "a")), LrcFormat.parseLrclib(text))
    }

    @Test
    fun `empty timed lines are kept as breaks`() {
        assertEquals(listOf(LrcLine(5_000, "")), LrcFormat.parseLrclib("[00:05.00] "))
    }

    @Test
    fun `windows line endings and a byte order mark are handled`() {
        assertEquals(
            listOf(LrcLine(1_000, "a"), LrcLine(2_000, "b")),
            LrcFormat.parseLrclib("\uFEFF[00:01.00]a\r\n[00:02.00]b\r\n"),
        )
    }

    // Rendering

    @Test
    fun `rendering writes three digit milliseconds and newline endings`() {
        assertEquals(
            "[00:17.130]I feel\n[01:05.000]x\n",
            LrcFormat.render(listOf(LrcLine(17_130, "I feel"), LrcLine(65_000, "x"))),
        )
    }

    @Test
    fun `minutes past an hour keep counting`() {
        assertEquals("[75:01.002]late\n", LrcFormat.render(listOf(LrcLine(75 * 60_000L + 1_002, "late"))))
    }

    @Test
    fun `the written text and its bytes stay as KJB writes them, every field padded and minutes past 99 in full`() {
        val lines = listOf(
            LrcLine(0, ""),
            LrcLine(1_005, "Wren"),
            LrcLine(59_999, "Auk"),
            LrcLine(9 * 60_000L + 7_050, "\u064A\u0627 \u0644\u064A\u0644"),
            LrcLine(99 * 60_000L + 59_999, "Gr\u00F6\u00DFe"),
            LrcLine(100 * 60_000L + 1, "late"),
            LrcLine(1_234 * 60_000L + 5_600, "\uD83C\uDFB5 x"),
        )
        assertEquals(
            "[00:00.000]\n[00:01.005]Wren\n[00:59.999]Auk\n[09:07.050]\u064A\u0627 \u0644\u064A\u0644\n[99:59.999]Gr\u00F6\u00DFe\n" +
                "[100:00.001]late\n[1234:05.600]\uD83C\uDFB5 x\n",
            LrcFormat.render(lines),
        )
        assertEquals(
            "5b30303a30312e3030305dc39f20d98a20f09f8eb50a",
            LrcFormat.encode("[00:01.000]\u00DF \u064A \uD83C\uDFB5\n").joinToString("") { "%02x".format(it) },
        )
    }

    @Test
    fun `a negative time keeps the text String format gave it, the sign before the zeros`() {
        assertEquals(
            "[00:00.-05]Wren\n[00:-1.-05]Auk\n[-1:00.000]\n",
            LrcFormat.render(listOf(LrcLine(-5, "Wren"), LrcLine(-1_005, "Auk"), LrcLine(-60_000, ""))),
        )
    }

    @Test
    fun `conversion turns LRCLIB centiseconds into Samsung milliseconds`() {
        val text = ready("[00:01.13]one\n[00:02]two\n[00:03.5]three")
        assertEquals("[00:01.130]one\n[00:02.000]two\n[00:03.500]three\n", text)
    }

    @Test
    fun `conversion expands and sorts`() {
        val text = ready("[00:03.00]c\n[00:01.00][00:04.00]a\n[00:02.00]b")
        assertEquals("[00:01.000]a\n[00:02.000]b\n[00:03.000]c\n[00:04.000]a\n", text)
    }

    @Test
    fun `what conversion writes reads back as the lines it was made of, whatever invisible characters stood between the times`() {
        val synced = "[00:01.00]\u200B[00:02.00]a\n\u0085[00:03.00]b\n[00:04.00]\u200B[0:\uD835\uDFCE]c"
        assertEquals("[00:01.000]a\n[00:02.000]a\n[00:03.000]b\n[00:04.000]c\n", ready(synced))
        assertEquals(LrcFormat.parseLrclib(synced), LrcFormat.parseLrclib(ready(synced)))
    }

    @Test
    fun `encoded output is UTF-8 without a byte order mark`() {
        val bytes = LrcFormat.encode(ready("[00:01.00]Größe\n[00:02.00]è\n[00:03.00]c"))
        val expected = "[00:01.000]Größe\n".toByteArray(Charsets.UTF_8)
        assertEquals('['.code.toByte(), bytes[0])
        assertArrayEquals(expected, bytes.copyOfRange(0, expected.size))
    }

    // Samsung parser model

    @Test
    fun `the Samsung model reads the fraction as raw milliseconds`() {
        assertEquals(listOf(LrcLine(1_013, "a")), LrcFormat.parseLikeSamsung("[00:01.13]a"))
        assertEquals(listOf(LrcLine(1_005, "a")), LrcFormat.parseLikeSamsung("[00:01.5]a"))
        assertEquals(listOf(LrcLine(1_500, "a")), LrcFormat.parseLikeSamsung("[00:01.500]a"))
    }

    @Test
    fun `the Samsung model drops what Samsung drops`() {
        val text = "[00:01]no fraction\n[00:02,50]comma\n[ar:Artist]\n [00:03.000]leading space\nuntimed"
        assertEquals(emptyList<LrcLine>(), LrcFormat.parseLikeSamsung(text))
        assertEquals(emptyList<LrcLine>(), LrcFormat.parseLikeSamsung("\uFEFF[00:01.000]bom"))
    }

    @Test
    fun `the Samsung model reads a time only from digits that make a number, Arabic ones too`() {
        assertEquals(listOf(LrcLine(65_005, "b")), LrcFormat.parseLikeSamsung("[00:0\uD835\uDFCE.00]a\n[٠١:٠٥.٠٠٥]b\n"))
        assertEquals(LrcProblem.TOO_FEW_LINES, LrcFormat.validate("[00:0\uD835\uDFCE.00]a\n", threeMinutes))
    }

    @Test
    fun `the Samsung model uses the first timestamp and merges equal times`() {
        assertEquals(
            listOf(LrcLine(1_000, "a"), LrcLine(2_000, "b\nc")),
            LrcFormat.parseLikeSamsung("[00:01.000][00:09.000]a\n[00:02.000]b\n[00:02.000]c\n"),
        )
    }

    // Validation

    @Test
    fun `plain text is rejected`() {
        assertEquals(LrcProblem.TOO_FEW_LINES, LrcFormat.validate("just\nplain\nwords\n", threeMinutes))
        assertEquals(Conversion.Rejected(LrcProblem.TOO_FEW_LINES), LrcFormat.convert("just\nplain\nwords", threeMinutes))
    }

    @Test
    fun `fewer than three timed lines are rejected`() {
        assertEquals(LrcProblem.TOO_FEW_LINES, LrcFormat.validate("[00:01.000]a\n[00:02.000]b\n", threeMinutes))
    }

    @Test
    fun `lines that are all blank are rejected`() {
        val text = "[00:01.000]\n[00:02.000] \n[00:03.000]\n[00:04.000]a\n"
        assertEquals(LrcProblem.TOO_FEW_LINES, LrcFormat.validate(text, threeMinutes))
    }

    @Test
    fun `timestamps past the end of the track are rejected`() {
        val text = "[00:01.000]a\n[00:02.000]b\n[03:05.001]c\n"
        assertEquals(LrcProblem.PAST_DURATION, LrcFormat.validate(text, threeMinutes))
        assertNull(LrcFormat.validate("[00:01.000]a\n[00:02.000]b\n[03:05.000]c\n", threeMinutes))
    }

    @Test
    fun `times out of order are rejected`() {
        val text = "[00:02.000]b\n[00:01.000]a\n[00:03.000]c\n"
        assertEquals(LrcProblem.NOT_ASCENDING, LrcFormat.validate(text, threeMinutes))
    }

    @Test
    fun `a byte order mark is rejected`() {
        val text = "\uFEFF[00:01.000]a\n[00:02.000]b\n[00:03.000]c\n"
        assertEquals(LrcProblem.BYTE_ORDER_MARK, LrcFormat.validate(text, threeMinutes))
    }

    @Test
    fun `a good file is valid`() {
        assertNull(LrcFormat.validate("[00:01.000]a\n[00:02.000]\n[00:03.000]b\n[00:04.000]c\n", threeMinutes))
    }

    @Test
    fun `conversion rejects lyrics longer than the track`() {
        val text = "[00:01.00]a\n[00:02.00]b\n[04:00.00]c"
        assertEquals(Conversion.Rejected(LrcProblem.PAST_DURATION), LrcFormat.convert(text, threeMinutes))
    }

    // Sidecar path

    @Test
    fun `the sidecar replaces the extension after the last dot`() {
        assertEquals("/storage/emulated/0/Music/Song.lrc", LrcFormat.sidecarPath("/storage/emulated/0/Music/Song.mp3"))
        assertEquals("/m/A.B. Song.lrc", LrcFormat.sidecarPath("/m/A.B. Song.FLAC"))
        assertEquals("/m.dir/Song.lrc", LrcFormat.sidecarPath("/m.dir/Song.m4a"))
    }

    @Test
    fun `a file without an extension has no sidecar`() {
        assertNull(LrcFormat.sidecarPath("/m.dir/Song"))
        assertNull(LrcFormat.sidecarPath("/m/.hidden"))
    }
}
