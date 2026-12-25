package app.lyrify.lyrics

import app.lyrify.audio.ReplayGainTags
import app.lyrify.inflate
import app.lyrify.lyrics.LyricsTagFixtures.LATIN1
import app.lyrify.lyrics.LyricsTagFixtures.UTF16
import app.lyrify.lyrics.LyricsTagFixtures.UTF16BE
import app.lyrify.lyrics.LyricsTagFixtures.frame
import app.lyrify.lyrics.LyricsTagFixtures.frame22
import app.lyrify.lyrics.LyricsTagFixtures.freeform
import app.lyrify.lyrics.LyricsTagFixtures.sylt
import app.lyrify.lyrics.LyricsTagFixtures.txxx
import app.lyrify.lyrics.LyricsTagFixtures.uslt
import app.lyrify.tags.PayloadFile
import app.lyrify.tags.PayloadHash
import app.lyrify.tags.TagFixtures
import okio.Buffer
import okio.Deflater
import okio.DeflaterSink
import okio.FileSystem
import okio.IOException
import okio.use
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.measureTimedValue

/** Lyrics read from a song file's own tags, in each format KJB knows, through Okio's paths as the iPhone reads them. Made-up words only. */
class EmbeddedLyricsTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-lyrics-${Random.nextLong().toULong()}").also { files.createDirectories(it) }

    @AfterTest
    fun deleteFolder() = files.deleteRecursively(folder)

    private val plain = "Made-up harbour line\nMade-up second line"
    private val lines = listOf(10_000L to "Made-up dawn", 25_500L to "Made-up noon", 40_250L to "Made-up dusk")
    private val lrc = "[00:10.000]Made-up dawn\n[00:25.500]Made-up noon\n[00:40.250]Made-up dusk\n"

    /** [lrc] as a text field holds it, read back trimmed. */
    private val lrcText = lrc.trimEnd()

    private fun read(name: String, bytes: ByteArray): TagLyrics? = EmbeddedLyrics.read((folder / name).also { files.write(it) { write(bytes) } })

    /** [body] zlib-compressed, after its size as ID3v2.3 puts it before a compressed frame's data. */
    private fun compressed(body: ByteArray): ByteArray =
        Buffer().writeInt(body.size).also { out -> DeflaterSink(out, Deflater()).use { it.write(Buffer().write(body), body.size.toLong()) } }.readByteArray()

    // ID3v2

    @Test
    fun `an MP3's USLT frame is plain lyrics in each text encoding`() {
        assertEquals(TagLyrics.Plain(plain), read("a.mp3", LyricsTagFixtures.mp3(frame("USLT", uslt(plain)))))
        assertEquals(TagLyrics.Plain(plain), read("b.mp3", LyricsTagFixtures.mp3(frame("USLT", uslt(plain, UTF16, description = "Made-up")), version = 3)))
        assertEquals(TagLyrics.Plain(plain), read("c.mp3", LyricsTagFixtures.mp3(frame("USLT", uslt(plain, UTF16BE)))))
        assertEquals(TagLyrics.Plain("Made-up café line"), read("d.mp3", LyricsTagFixtures.mp3(frame("USLT", uslt("Made-up café line", LATIN1)), version = 3)))
    }

    @Test
    fun `a USLT frame holding timed lines is synced lyrics`() {
        val text = "[00:10.00]Made-up dawn\r\n[00:25.50]Made-up noon\r\n[00:40.25]Made-up dusk"
        val read = read("a.mp3", LyricsTagFixtures.mp3(frame("USLT", uslt(text))))
        assertEquals(TagLyrics.Synced("[00:10.00]Made-up dawn\n[00:25.50]Made-up noon\n[00:40.25]Made-up dusk"), read)
        assertEquals("Made-up dawn\nMade-up noon\nMade-up dusk", read?.words)
    }

    @Test
    fun `a SYLT frame in milliseconds is synced lyrics a line each`() {
        assertEquals(TagLyrics.Synced(lrc), read("a.mp3", LyricsTagFixtures.mp3(frame("SYLT", sylt(lines)))))
        assertEquals(TagLyrics.Synced(lrc), read("b.mp3", LyricsTagFixtures.mp3(frame("SYLT", sylt(lines, UTF16)), version = 3)))
    }

    @Test
    fun `a SYLT frame of words joins them into lines at each new line`() {
        val words = listOf(10_000L to "Made-", 10_400L to "up ", 10_800L to "dawn", 25_500L to "\nMade-up ", 26_000L to "noon", 40_250L to "\nMade-up dusk")
        assertEquals(TagLyrics.Synced(lrc), read("a.mp3", LyricsTagFixtures.mp3(frame("SYLT", sylt(words)))))
    }

    @Test
    fun `a SYLT frame timed in MPEG frames or not of words is left out`() {
        assertNull(read("a.mp3", LyricsTagFixtures.mp3(frame("SYLT", sylt(lines, format = 1)))))
        assertNull(read("b.mp3", LyricsTagFixtures.mp3(frame("SYLT", sylt(lines, contentType = 5)))))
        assertEquals(TagLyrics.Plain(plain), read("c.mp3", LyricsTagFixtures.mp3(frame("SYLT", sylt(lines, format = 1)), frame("USLT", uslt(plain)))))
    }

    @Test
    fun `synced lyrics win over plain ones wherever they are in the tag`() {
        assertEquals(TagLyrics.Synced(lrc), read("a.mp3", LyricsTagFixtures.mp3(frame("USLT", uslt(plain)), frame("SYLT", sylt(lines)))))
    }

    @Test
    fun `other frames a cover among them are stepped over`() {
        val cover = frame("APIC", byteArrayOf(0) + "image/jpeg".encodeToByteArray() + byteArrayOf(0, 3, 0) + ByteArray(300_000) { 7 })
        val title = frame("TIT2", byteArrayOf(3) + "Made-up Title".encodeToByteArray())
        assertEquals(TagLyrics.Plain(plain), read("a.mp3", LyricsTagFixtures.mp3(title, cover, frame("USLT", uslt(plain)))))
    }

    @Test
    fun `ID3v2_2's ULT and SLT frames are read too`() {
        assertEquals(TagLyrics.Plain(plain), read("a.mp3", LyricsTagFixtures.mp3(frame22("ULT", uslt(plain, LATIN1)), version = 2)))
        assertEquals(TagLyrics.Synced(lrc), read("b.mp3", LyricsTagFixtures.mp3(frame22("SLT", sylt(lines, LATIN1)), version = 2)))
    }

    @Test
    fun `an unsynchronised frame one with a data length and a compressed one are read`() {
        // 0xFF before a 0x00 in the text: unsynchronisation adds a 0x00 after it.
        val body = uslt("Made-up ÿ line", LATIN1)
        val unsynced = Buffer().apply { body.forEach { writeByte(it.toInt()); if (it == 0xFF.toByte()) writeByte(0) } }.readByteArray()
        val withLength = LyricsTagFixtures.syncsafe(body.size) + unsynced
        assertEquals(TagLyrics.Plain("Made-up ÿ line"), read("a.mp3", LyricsTagFixtures.mp3(frame("USLT", withLength, flags = 0x03))))

        assertEquals(TagLyrics.Plain(plain), read("b.mp3", LyricsTagFixtures.mp3(frame("USLT", compressed(uslt(plain)), version = 3, flags = 0x80), version = 3)))
    }

    @Test
    fun `a 2_3 tag unsynchronised as a whole is read`() {
        val frames = frame("USLT", uslt("Made-up ÿ line", LATIN1), version = 3)
        val unsynced = Buffer().apply { frames.forEach { writeByte(it.toInt()); if (it == 0xFF.toByte()) writeByte(0) } }.readByteArray()
        val tag = TagFixtures.id3v2(unsynced, version = 3).also { it[5] = 0x80.toByte() }
        assertEquals(TagLyrics.Plain("Made-up ÿ line"), read("a.mp3", TagFixtures.mp3(tag = tag)))
    }

    @Test
    fun `an encrypted frame a frame that runs past the tag and blank lyrics are nothing`() {
        assertNull(read("a.mp3", LyricsTagFixtures.mp3(frame("USLT", byteArrayOf(1) + uslt(plain), flags = 0x04))))
        val tooLong = frame("USLT", uslt(plain)).also { it[7] = 0x7F }
        assertNull(read("b.mp3", LyricsTagFixtures.mp3(tooLong)))
        assertNull(read("c.mp3", LyricsTagFixtures.mp3(frame("USLT", uslt(" \n ")))))
    }

    // Vorbis comments and M4A

    @Test
    fun `FLAC's LYRICS and UNSYNCEDLYRICS comments are read synced first`() {
        assertEquals(TagLyrics.Plain(plain), read("a.flac", LyricsTagFixtures.flac("TITLE" to "Made-up", "UNSYNCEDLYRICS" to plain)))
        assertEquals(TagLyrics.Synced(lrcText), read("b.flac", LyricsTagFixtures.flac("lyrics" to lrc)))
        assertEquals(TagLyrics.Synced(lrcText), read("c.flac", LyricsTagFixtures.flac("UNSYNCED LYRICS" to plain, "LYRICS" to lrc)))
        val behindId3 = TagFixtures.flac(comment = LyricsTagFixtures.vorbisComment("LYRICS" to plain), id3Prefix = TagFixtures.id3v2(ByteArray(0), padding = 64))
        assertEquals(TagLyrics.Plain(plain), read("d.flac", behindId3))
    }

    @Test
    fun `Ogg Vorbis and Opus comments are read`() {
        assertEquals(TagLyrics.Plain(plain), read("a.ogg", LyricsTagFixtures.oggVorbis("LYRICS" to plain)))
        assertEquals(TagLyrics.Synced(lrcText), read("b.opus", LyricsTagFixtures.opus("ARTIST" to "Made-up", "LYRICS" to lrc)))
        // A comment header longer than one page.
        assertEquals(TagLyrics.Plain(plain), read("c.ogg", LyricsTagFixtures.oggVorbis("DESCRIPTION" to "x".repeat(70_000), "LYRICS" to plain)))
    }

    @Test
    fun `an M4A's lyrics item is read its moov after the audio`() {
        assertEquals(TagLyrics.Plain(plain), read("a.m4a", LyricsTagFixtures.m4a(plain)))
        assertEquals(TagLyrics.Synced(lrcText), read("b.m4a", LyricsTagFixtures.m4a(lrc)))
    }

    @Test
    fun `an M4A's UTF-16 lyrics and a box with a 64-bit size are read`() {
        val text = plain.fold(Buffer().writeInt(2).writeInt(0)) { out, c -> out.writeShort(c.code) }.readByteArray()
        assertEquals(TagLyrics.Plain(plain), read("a.m4a", LyricsTagFixtures.m4aOf(TagFixtures.box("©lyr", TagFixtures.box("data", text)))))
        val long = Buffer().writeInt(1).writeUtf8("data").writeLong(16L + text.size).write(text).readByteArray()
        assertEquals(TagLyrics.Plain(plain), read("b.m4a", LyricsTagFixtures.m4aOf(TagFixtures.box("©lyr", long))))
        assertNull(read("c.m4a", LyricsTagFixtures.m4aOf(TagFixtures.box("©lyr", long.also { it[8] = 0x7F }))))
    }

    // How a file is read

    /** [bytes] as an open file that gives [step] bytes at a time, up to [end], where it gives -1 or, when [fails], an error. */
    private class Opened(private val bytes: ByteArray, private val step: Int = Int.MAX_VALUE, private val end: Int = bytes.size, private val fails: Boolean = false) : PayloadFile {
        var closed = 0
        var given = 0L

        override fun size(): Long = bytes.size.toLong()

        override fun read(at: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (at >= end) return if (fails) throw IOException("made-up") else -1
            val count = minOf(length, step, end - at.toInt())
            bytes.copyInto(into, offset, at.toInt(), at.toInt() + count)
            given += count
            return count
        }

        override fun close() {
            closed++
        }
    }

    @Test
    fun `a file that gives a few bytes at a time is read whole and closed`() {
        for (step in listOf(1, 3)) {
            val file = Opened(LyricsTagFixtures.mp3(frame("USLT", uslt(plain))), step)
            assertEquals(TagLyrics.Plain(plain), EmbeddedLyrics.read("a.mp3") { file })
            assertEquals(1, file.closed)
        }
    }

    @Test
    fun `a file that ends early or fails while it is read has no lyrics and is closed`() {
        val bytes = LyricsTagFixtures.mp3(frame("USLT", uslt(plain)))
        for (fails in listOf(false, true)) {
            val file = Opened(bytes, end = 40, fails = fails)
            assertNull(EmbeddedLyrics.read("a.mp3") { file })
            assertEquals(1, file.closed)
        }
        val broken = Opened(LyricsTagFixtures.oggVorbis("LYRICS" to plain).also { it[0] = 0 })
        assertNull(EmbeddedLyrics.read("a.ogg") { broken })
        assertEquals(1, broken.closed)
    }

    @Test
    fun `a file that gives nothing each time it is asked is not asked forever`() {
        var asked = 0
        val file = object : PayloadFile {
            override fun size(): Long = 1_000

            override fun read(at: Long, into: ByteArray, offset: Int, length: Int): Int = 0.also { check(++asked < 100) { "asked again and again" } }

            override fun close() = Unit
        }

        assertNull(EmbeddedLyrics.read("a.mp3") { file })
        assertNull(PayloadHash.of("a.mp3", { file }))
        assertFailsWith<IOException> { PayloadHash.fileHash(file) }
    }

    // Files made to use up memory or time

    @Test
    fun `thousands of lyrics frames do not fill the memory and the first is the one read`() {
        val packed = compressed(uslt("A".repeat(500_000)))
        val frames = Buffer().write(frame("USLT", uslt(plain), version = 3))
        repeat(2_000) { frames.write(frame("USLT", packed, version = 3, flags = 0x80)) }

        // An OutOfMemoryError, about 1 GB of text on the JVM's 512 MB, counts as nothing read.
        assertEquals(TagLyrics.Plain(plain), runCatching { read("a.mp3", LyricsTagFixtures.mp3(frames.readByteArray(), version = 3)) }.getOrNull())
    }

    @Test
    fun `lyrics frames that unpack to 4 MB or to nothing are the last ones unpacked`() {
        val whole = compressed(uslt("A".repeat(500_000)))
        val tooBig = compressed(uslt("A".repeat(600_000)))
        val broken = whole.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        for ((name, packed) in listOf("whole" to whole, "too big" to tooBig, "broken" to broken)) {
            val frames = Buffer().write(frame("USLT", uslt(plain), version = 3))
            repeat(2_000) { frames.write(frame("USLT", packed, version = 3, flags = 0x80)) }
            val file = Opened(LyricsTagFixtures.mp3(frames.readByteArray(), version = 3))

            assertEquals(TagLyrics.Plain(plain), EmbeddedLyrics.read("a.mp3") { file }, name)
            // The headers of all the frames, and the data of nine; the data of all of them is 1 MB.
            assertTrue(file.given < 50_000, "$name: ${file.given} bytes")
        }
    }

    @Test
    fun `the frames after synced lyrics are not read`() {
        val file = Opened(LyricsTagFixtures.mp3(frame("USLT", uslt(plain)), frame("SYLT", sylt(lines)), frame("USLT", uslt("A".repeat(300_000)))))
        assertEquals(TagLyrics.Synced(lrc), EmbeddedLyrics.read("a.mp3") { file })
        assertTrue(file.given < 10_000, "${file.given} bytes")
    }

    @Test
    fun `a line's times are read from short pieces of it as Android copies all that a regex is handed`() {
        var longest = 0
        val lines = LrcFormat.parseLrclib(" [0:01] [1234:59.123]\u00A0[0:3:5]".repeat(500) + " Made-up [0:04] dawn") { piece ->
            longest = maxOf(longest, piece.length)
            LrcFormat.stamp(piece)
        }

        assertEquals("[1234:59.123]".length, longest)
        assertEquals(1_500, lines.size)
        assertEquals(listOf(1_000L, 3_500L, 74_099_123L), lines.map { it.timeMs }.distinct())
        assertEquals("Made-up [0:04] dawn", lines.first().text)
    }

    // The test above holds the work; the minute is a guard against a line that never ends, on the JVM and the iPhone.
    @Test
    fun `a line of lyrics with a great many times is read`() {
        val (read, took) = measureTimedValue { EmbeddedLyrics.fromText("[0:0]".repeat(400_000) + "dawn") }
        assertEquals(400_000, read?.words?.lines()?.size)
        assertTrue(took < 1.minutes, "$took")
    }

    @Test
    fun `a long line with a great many times is no lyrics as its words would fill the memory`() {
        assertNull(read("a.flac", LyricsTagFixtures.flac("LYRICS" to "[0:0]".repeat(1_000) + "A".repeat(100_000))))
        assertEquals(TagLyrics.Synced("[0:0][0:9]Made-up dawn"), read("b.flac", LyricsTagFixtures.flac("LYRICS" to "[0:0][0:9]Made-up dawn")))

        // One piece of a SYLT frame may hold times of its own: this one is a frame of some 600 bytes, and 8 billion characters of words.
        fun synced(piece: String) = read("c.mp3", LyricsTagFixtures.mp3(frame("SYLT", compressed(sylt(listOf(10_000L to piece))), version = 3, flags = 0x80), version = 3))
        assertNull(synced("[0:0]".repeat(20_000) + "A".repeat(400_000))?.let { it::class.simpleName })
        assertEquals(TagLyrics.Synced("[00:10.000][0:0][0:9]Made-up dawn\n"), synced("[0:0][0:9]Made-up dawn"))
    }

    // ReplayGain, by the rules LevellingTagsTest holds Android to

    private val gains = ReplayGainTags(trackGainDb = -7.85f, trackPeak = 0.988525f, albumGainDb = 1.2f, albumPeak = 1.012207f)
    private val fields = arrayOf("REPLAYGAIN_TRACK_GAIN" to "-7.85 dB", "replaygain_track_peak" to "0.988525", "ReplayGain_Album_Gain" to "+1.20 dB", "REPLAYGAIN_ALBUM_PEAK" to "1.012207")

    private fun replayGain(name: String, bytes: ByteArray): ReplayGainTags = EmbeddedLyrics.replayGain((folder / name).also { files.write(it) { write(bytes) } })

    @Test
    fun `ReplayGain track and album gain read from ID3 and Vorbis and MP4 fixtures`() {
        val lyrics = frame("USLT", uslt(plain))
        for (encoding in listOf(LATIN1, UTF16, UTF16BE, LyricsTagFixtures.UTF8)) {
            val frames = fields.map { (name, value) -> frame("TXXX", txxx(name, value, encoding = encoding)) }
            assertEquals(gains, replayGain("a$encoding.mp3", LyricsTagFixtures.mp3(lyrics, *frames.toTypedArray())), "encoding $encoding")
        }
        val old = fields.map { (name, value) -> frame22("TXX", txxx(name, value, encoding = LATIN1)) }
        assertEquals(gains, replayGain("b.mp3", LyricsTagFixtures.mp3(*old.toTypedArray(), version = 2)))
        assertEquals(gains, replayGain("c.flac", LyricsTagFixtures.flac("LYRICS" to plain, *fields)))
        assertEquals(gains, replayGain("d.ogg", LyricsTagFixtures.oggVorbis(*fields)))
        assertEquals(gains, replayGain("e.opus", LyricsTagFixtures.opus(*fields)))
        val items = fields.map { (name, value) -> freeform("com.apple.iTunes", name, value) }.toTypedArray()
        assertEquals(gains, replayGain("f.m4a", LyricsTagFixtures.m4a(plain, *items)))
        assertEquals(gains, replayGain("g.m4b", LyricsTagFixtures.m4a(plain, *items)))
        assertEquals(TagLyrics.Plain(plain), read("f.m4a", LyricsTagFixtures.m4a(plain, *items)))
    }

    @Test
    fun `a TXXX frame of ID3v2_3 gives its gain and UTF-16 without a byte order mark is big-endian as Media3 reads it`() {
        for (encoding in listOf(LATIN1, UTF16)) {
            val frames = fields.map { (name, value) -> frame("TXXX", txxx(name, value, encoding = encoding), version = 3) }
            assertEquals(gains, replayGain("a$encoding.mp3", LyricsTagFixtures.mp3(*frames.toTypedArray(), version = 3)), "encoding $encoding")
        }
        // LevellingTagsTest has Media3's answer for the same five.
        fun gain(description: ByteArray, value: ByteArray): Float? =
            replayGain("b.mp3", LyricsTagFixtures.mp3(frame("TXXX", byteArrayOf(UTF16.toByte()) + description + value, version = 3), version = 3)).trackGainDb
        val name = LyricsTagFixtures.string("REPLAYGAIN_TRACK_GAIN", UTF16BE, terminated = true)
        val value = LyricsTagFixtures.string("-6.00 dB", UTF16BE, terminated = false)
        assertEquals(-6f, gain(name, value))
        assertEquals(-6f, gain(LyricsTagFixtures.string("REPLAYGAIN_TRACK_GAIN", UTF16, terminated = true), value))
        val marked = LyricsTagFixtures.string("-6.00 dB", UTF16, terminated = false)
        assertEquals(-6f, gain(name, marked))
        assertNull(gain(name, marked.drop(2).toByteArray()))
        assertNull(gain(name, marked + 0), "a byte over is a character of its own")
    }

    @Test
    fun `a reference loudness and FLAC's R128 gains count`() {
        val reference = arrayOf("REPLAYGAIN_REFERENCE_LOUDNESS" to "-14.00 LUFS", "REPLAYGAIN_TRACK_GAIN" to "-2.00 dB")
        assertEquals(ReplayGainTags(trackGainDb = -6f), replayGain("a.mp3", LyricsTagFixtures.mp3(*reference.map { (name, value) -> frame("TXXX", txxx(name, value)) }.toTypedArray())))
        assertEquals(ReplayGainTags(trackGainDb = -6f), replayGain("b.flac", LyricsTagFixtures.flac(*reference)))
        assertEquals(ReplayGainTags(trackGainDb = -6f), replayGain("c.m4a", LyricsTagFixtures.m4a(plain, *reference.map { (name, value) -> freeform("com.apple.iTunes", name, value) }.toTypedArray())))
        assertEquals(ReplayGainTags(trackGainDb = -4f, albumGainDb = 6f), replayGain("d.flac", LyricsTagFixtures.flac("REPLAYGAIN_ALBUM_GAIN" to "-3.00 dB", "R128_TRACK_GAIN" to "-2304", "R128_ALBUM_GAIN" to "256")))
    }

    @Test
    fun `a gain that cannot be read is skipped for the next one with its key and the other tags still count`() {
        val broken = arrayOf("REPLAYGAIN_TRACK_GAIN" to "3,5 dB", "REPLAYGAIN_TRACK_PEAK" to "loud", "REPLAYGAIN_TRACK_GAIN" to "-1.50 dB", "REPLAYGAIN_ALBUM_GAIN" to "")
        val read = ReplayGainTags(trackGainDb = -1.5f)
        assertEquals(read, replayGain("a.mp3", LyricsTagFixtures.mp3(*broken.map { (name, value) -> frame("TXXX", txxx(name, value)) }.toTypedArray())))
        assertEquals(read, replayGain("b.flac", LyricsTagFixtures.flac(*broken)))
        assertEquals(read, replayGain("c.m4a", LyricsTagFixtures.m4a(plain, *broken.map { (name, value) -> freeform("com.apple.iTunes", name, value) }.toTypedArray())))
    }

    @Test
    fun `the first value of a TXXX frame and the last data of a freeform item count as Media3 takes them`() {
        assertEquals(ReplayGainTags(trackGainDb = -3.5f), replayGain("a.mp3", LyricsTagFixtures.mp3(frame("TXXX", txxx("REPLAYGAIN_TRACK_GAIN", "-3.50 dB", "+9.00 dB")))))
        assertEquals(ReplayGainTags(trackGainDb = 9f), replayGain("b.m4a", LyricsTagFixtures.m4a(plain, freeform("com.apple.iTunes", "REPLAYGAIN_TRACK_GAIN", "-3.50 dB", "+9.00 dB"))))
    }

    @Test
    fun `R128 gains count in comments only and another domain's or another frame's gain does not`() {
        assertEquals(ReplayGainTags(trackGainDb = -4f), replayGain("a.opus", LyricsTagFixtures.opus("REPLAYGAIN_TRACK_GAIN" to "-3.00 dB", "R128_TRACK_GAIN" to "-2304")))
        assertEquals(ReplayGainTags.NONE, replayGain("b.mp3", LyricsTagFixtures.mp3(frame("TXXX", txxx("R128_TRACK_GAIN", "-2304")), frame("TCOM", txxx("REPLAYGAIN_TRACK_GAIN", "-6.00 dB")))))
        assertEquals(ReplayGainTags.NONE, replayGain("c.m4a", LyricsTagFixtures.m4a(plain, freeform("org.example.notes", "REPLAYGAIN_TRACK_GAIN", "-9.00 dB"))))
    }

    @Test
    fun `a compressed TXXX frame gives no gain as Media3 skips it`() {
        val gain = compressed(txxx("REPLAYGAIN_TRACK_GAIN", "-9.00 dB"))
        for ((version, flags) in listOf(3 to 0x80, 4 to 0x09)) {
            val album = frame("TXXX", txxx("REPLAYGAIN_ALBUM_GAIN", "-2.00 dB"), version = version)
            assertEquals(ReplayGainTags(albumGainDb = -2f), replayGain("a$version.mp3", LyricsTagFixtures.mp3(frame("TXXX", gain, version = version, flags = flags), album, version = version)), "version $version")
        }
    }

    @Test
    fun `a FLAC's comments win over the ID3 tag before them`() {
        val id3 = TagFixtures.id3v2(frame("TXXX", txxx("REPLAYGAIN_TRACK_GAIN", "-9.00 dB")) + frame("TXXX", txxx("REPLAYGAIN_ALBUM_GAIN", "-2.00 dB")), version = 4)
        val both = TagFixtures.flac(comment = LyricsTagFixtures.vorbisComment("REPLAYGAIN_TRACK_GAIN" to "-4.00 dB"), id3Prefix = id3)
        assertEquals(ReplayGainTags(trackGainDb = -4f, albumGainDb = -2f), replayGain("a.flac", both))
    }

    @Test
    fun `no gain or a broken file or no file at all is none`() {
        assertEquals(ReplayGainTags.NONE, replayGain("a.mp3", TagFixtures.mp3()))
        assertEquals(ReplayGainTags.NONE, replayGain("b.mp3", LyricsTagFixtures.mp3(frame("TXXX", ByteArray(0)), frame("TXXX", byteArrayOf(3)))))
        assertEquals(ReplayGainTags.NONE, replayGain("c.m4a", LyricsTagFixtures.m4a(plain, freeform("com.apple.iTunes", "REPLAYGAIN_TRACK_GAIN"))))
        val m4a = LyricsTagFixtures.m4a(plain, freeform("com.apple.iTunes", "REPLAYGAIN_TRACK_GAIN", "-9.00 dB"))
        assertEquals(ReplayGainTags(trackGainDb = -9f), replayGain("d.m4a", m4a))
        assertEquals(ReplayGainTags.NONE, replayGain("d.m4a", m4a.dropLast(1).toByteArray()))
        val mp3 = LyricsTagFixtures.mp3(frame("TXXX", txxx("REPLAYGAIN_TRACK_GAIN", "-9.00 dB")))
        assertEquals(ReplayGainTags(trackGainDb = -9f), replayGain("e.mp3", mp3))
        assertEquals(ReplayGainTags.NONE, replayGain("e.wav", mp3))
        assertEquals(ReplayGainTags.NONE, EmbeddedLyrics.replayGain(folder / "missing.mp3"))
    }

    @Test
    fun `only so many gain fields are looked at and other names do not count among them`() {
        fun fields(name: String, count: Int) = (List(count) { name to "loud" } + ("REPLAYGAIN_TRACK_GAIN" to "-1.50 dB")).toTypedArray()
        assertEquals(ReplayGainTags(trackGainDb = -1.5f), replayGain("a.flac", LyricsTagFixtures.flac(*fields("REPLAYGAIN_TRACK_GAIN", 99))))
        assertEquals(ReplayGainTags.NONE, replayGain("b.flac", LyricsTagFixtures.flac(*fields("REPLAYGAIN_TRACK_GAIN", 100))))
        assertEquals(ReplayGainTags(trackGainDb = -1.5f), replayGain("c.flac", LyricsTagFixtures.flac(*fields("COMMENT", 1_000))))
        assertEquals(ReplayGainTags(trackGainDb = -1.5f), replayGain("d.mp3", LyricsTagFixtures.mp3(*fields("COMMENT", 1_000).map { (name, value) -> frame("TXXX", txxx(name, value)) }.toTypedArray())))
        assertEquals(ReplayGainTags(trackGainDb = -1.5f), replayGain("e.m4a", LyricsTagFixtures.m4a(plain, *fields("COMMENT", 1_000).map { (name, value) -> freeform("com.apple.iTunes", name, value) }.toTypedArray())))
    }

    // Nothing to read

    @Test
    fun `no lyrics another format a broken file or no file at all is nothing`() {
        assertNull(read("a.mp3", TagFixtures.mp3()))
        assertNull(read("b.mp3", TagFixtures.mp3(tag = null)))
        assertNull(read("c.flac", TagFixtures.flac()))
        assertNull(read("d.m4a", TagFixtures.m4a()))
        assertNull(read("e.ogg", TagFixtures.ogg(TagFixtures.vorbisPackets(), headers = 3)))
        assertNull(read("f.wav", LyricsTagFixtures.mp3(frame("USLT", uslt(plain)))))
        assertNull(read("g.mp3", LyricsTagFixtures.mp3(frame("USLT", uslt(plain))).copyOf(30)))
        assertNull(read("h.m4a", LyricsTagFixtures.m4a(plain).copyOf(2_100)))
        assertNull(read("i.flac", byteArrayOf(1, 2, 3)))
        assertNull(EmbeddedLyrics.read(folder / "missing.mp3"))
    }

    @Test
    fun `a compressed frame cut short or with a broken checksum is nothing`() {
        val whole = compressed(uslt(plain))
        for (length in 4 until whole.size) {
            assertNull(read("cut$length.mp3", LyricsTagFixtures.mp3(frame("USLT", whole.copyOf(length), version = 3, flags = 0x80), version = 3)), "cut to $length")
        }
        val badSum = whole.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        assertNull(read("sum.mp3", LyricsTagFixtures.mp3(frame("USLT", badSum, version = 3, flags = 0x80), version = 3)))
    }

    /** On the JVM through java.util.zip, on the simulator through the iPhone's; EmbeddedLyricsParityTest can't run that one. */
    @Test
    fun `this platform's own inflate gives a stream whole or not at all`() {
        // Random bytes don't shrink: the stream and what comes out both run over several of Okio's 8 KiB segments.
        val body = Random(6).nextBytes(20_000)
        val stream = Buffer().also { out -> DeflaterSink(out, Deflater()).use { it.write(Buffer().write(body), body.size.toLong()) } }.readByteArray()
        assertContentEquals(body, inflate(stream, body.size.toLong()))
        assertNull(inflate(stream, body.size - 1L), "over the limit")
        assertContentEquals(body, inflate(stream + "made-up junk".encodeToByteArray(), body.size.toLong()), "bytes after the end")
        assertNull(inflate(byteArrayOf(0x78, 0x20) + stream.copyOfRange(2, stream.size), body.size.toLong()), "a preset dictionary")
        (0 until stream.size step 97).plus(stream.size - 8 until stream.size).forEach { at ->
            assertNull(inflate(stream.copyOf(at), body.size.toLong())?.takeIf { it.isNotEmpty() }, "cut to $at")
            val flipped = stream.copyOf().also { it[at] = (it[at].toInt() xor 0x01).toByte() }
            inflate(flipped, 2L * body.size)?.let { assertContentEquals(body, it, "byte $at changed") }
        }
    }

    @Test
    fun `a FLAC's front cover is read whole and a broken one is none`() {
        fun picture(image: ByteArray, size: Int = image.size, kind: Int = 3, type: String = "image/jpeg") =
            Buffer().writeInt(kind).writeInt(type.length).writeUtf8(type).writeInt(5).writeUtf8("Cover").write(ByteArray(16)).writeInt(size).write(image).readByteArray()
        fun read(name: String, bytes: ByteArray) = EmbeddedLyrics.flacPicture((folder / name).also { files.write(it) { write(bytes) } })
        val image = Random(9).nextBytes(5_000_000)

        assertContentEquals(image, read("a.flac", TagFixtures.flac(picture = picture(image))))
        assertContentEquals(image, read("b.flac", TagFixtures.flac(picture = picture(image), id3Prefix = TagFixtures.id3v2(ByteArray(0), padding = 64))))
        assertNull(read("c.flac", TagFixtures.flac()))
        assertNull(read("d.flac", TagFixtures.flac(picture = picture(image, size = image.size + 1))))
        assertNull(read("e.flac", TagFixtures.flac(picture = picture(image, size = -1))))
        assertNull(read("f.flac", TagFixtures.flac(picture = ByteArray(6))))
        assertNull(read("g.flac", TagFixtures.flac(picture = picture(image)).copyOf(9_000)))
        assertNull(read("h.mp3", TagFixtures.mp3()))
        assertNull(EmbeddedLyrics.flacPicture(folder / "missing.flac"))

        /** A FLAC whose picture blocks are [pictures], in order. */
        fun flac(vararg pictures: ByteArray) = pictures.fold(TagFixtures.flac().copyOf(4 + 4 + 34)) { all, data ->
            all + byteArrayOf(6, (data.size shr 16).toByte(), (data.size shr 8).toByte(), data.size.toByte()) + data
        } + byteArrayOf(0x81.toByte(), 0, 0, 0)
        val back = byteArrayOf(4, 4)
        val front = byteArrayOf(3, 3)
        val unusable = listOf(picture(byteArrayOf(1), kind = 1), picture(byteArrayOf(2), kind = 2), picture("https://example.com/a.jpg".encodeToByteArray(), type = "-->"), picture(byteArrayOf(8), type = "text/plain"), picture(ByteArray(8 * 1024 * 1024)), picture(ByteArray(0)), picture(front, size = 90))
        assertContentEquals(front, read("i.flac", flac(*unusable.toTypedArray(), picture(back, kind = 4), picture(front, type = "IMAGE/PNG"), picture(byteArrayOf(5)))))
        assertContentEquals(back, read("j.flac", flac(*unusable.toTypedArray(), picture(back, kind = 4, type = ""), picture(byteArrayOf(6), kind = 6))))
        assertNull(read("k.flac", flac(*unusable.toTypedArray())))
        val cut = flac(picture(back, kind = 4), picture(front))
        assertContentEquals(back, read("l.flac", cut.copyOf(cut.size - 5)), "a front cover cut off after it")
        assertContentEquals(front, read("m.flac", cut.copyOf(cut.size - 4)), "a front cover that ends with the file")
    }
}
