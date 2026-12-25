package app.lyrify.lyrics

import app.lyrify.lyrics.LyricsTagFixtures.LATIN1
import app.lyrify.lyrics.LyricsTagFixtures.UTF16
import app.lyrify.lyrics.LyricsTagFixtures.UTF16BE
import app.lyrify.lyrics.LyricsTagFixtures.UTF8
import app.lyrify.lyrics.LyricsTagFixtures.frame
import app.lyrify.lyrics.LyricsTagFixtures.frame22
import app.lyrify.lyrics.LyricsTagFixtures.sylt
import app.lyrify.lyrics.LyricsTagFixtures.uslt
import app.lyrify.tags.TagFixtures
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Android's lyrics from each made-up song file, and from that file cut short or with a byte changed, as EmbeddedLyrics read
 * them before it moved to :shared (de30d17df^, over java.io): embedded-lyrics.txt was written by that code. A line is the
 * file, its lyrics' kind and hash, and one hash over all its damaged copies.
 */
class EmbeddedLyricsGoldenTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `Android reads from each fixture what it read before the move`() {
        assertEquals(File("src/androidHostTest/resources/lyrics/embedded-lyrics.txt").readText(), report(madeSongs(), folder.root, EmbeddedLyrics::read))
    }
}

internal fun report(songs: Map<String, ByteArray>, folder: File, read: (File) -> TagLyrics?): String = songs.entries.joinToString("") { (name, bytes) ->
    val file = File(folder, name)
    fun lyrics(bytes: ByteArray): String {
        file.writeBytes(bytes)
        return when (val found = read(file)) {
            null -> "none"
            is TagLyrics.Synced -> "synced ${found.lrc.encodeUtf8().sha256().hex()}"
            is TagLyrics.Plain -> "plain ${found.text.encodeUtf8().sha256().hex()}"
        }
    }
    // The tags are at one end or the other.
    val damaged = bytes.indices.filter { it < 250 || it >= bytes.size - 250 }.joinToString("\n") { at ->
        listOf(bytes.copyOf(at), bytes.copyOf().also { it[at] = (it[at].toInt() xor 0x01).toByte() }, bytes.copyOf().also { it[at] = 0xFF.toByte() }).joinToString(transform = ::lyrics)
    }
    "$name\t${lyrics(bytes)}\t${damaged.encodeUtf8().sha256().hex()}\n"
}

/** A song for each way KJB finds lyrics, or finds none, but a compressed frame: EmbeddedLyricsParityTest holds those. */
internal fun madeSongs(): Map<String, ByteArray> {
    val plain = "Made-up harbour line\nMade-up second line"
    val lrc = "[00:10.00]Made-up dawn\r\n[00:25.50]Made-up noon"
    val lines = listOf(10_000L to "Made-up dawn", 25_500L to "Made-up noon", 40_250L to "\nMade-up dusk")
    val latin = uslt("Made-up \u00FF line", LATIN1)
    fun unsynced(bytes: ByteArray) = Buffer().apply { bytes.forEach { writeByte(it.toInt()); if (it == 0xFF.toByte()) writeByte(0) } }.readByteArray()
    val encodings = listOf(LATIN1, UTF16, UTF16BE, UTF8)
    return encodings.associate { "uslt-$it.mp3" to LyricsTagFixtures.mp3(frame("USLT", uslt(plain, it, description = "Made-up"))) } +
        encodings.associate { "sylt-$it.mp3" to LyricsTagFixtures.mp3(frame("SYLT", sylt(lines, it), version = 3), version = 3) } +
        mapOf(
            "timed.mp3" to LyricsTagFixtures.mp3(frame("USLT", uslt(lrc))),
            "both.mp3" to LyricsTagFixtures.mp3(frame("USLT", uslt(plain)), frame("SYLT", sylt(lines))),
            "two-plain.mp3" to LyricsTagFixtures.mp3(frame("USLT", uslt(plain)), frame("USLT", uslt("Made-up other"))),
            "mpeg-frames.mp3" to LyricsTagFixtures.mp3(frame("SYLT", sylt(lines, format = 1)), frame("USLT", uslt(plain))),
            "chords.mp3" to LyricsTagFixtures.mp3(frame("SYLT", sylt(lines, contentType = 5))),
            "ult.mp3" to LyricsTagFixtures.mp3(frame22("ULT", uslt(plain, LATIN1)), version = 2),
            "slt.mp3" to LyricsTagFixtures.mp3(frame22("SLT", sylt(lines, LATIN1)), version = 2),
            "after-cover.mp3" to LyricsTagFixtures.mp3(frame("APIC", ByteArray(3_000) { 7 }), frame("USLT", uslt(plain))),
            "frame-unsynced.mp3" to LyricsTagFixtures.mp3(frame("USLT", LyricsTagFixtures.syncsafe(latin.size) + unsynced(latin), flags = 0x03)),
            "tag-unsynced.mp3" to TagFixtures.mp3(tag = TagFixtures.id3v2(unsynced(frame("USLT", latin, version = 3))).also { it[5] = 0x80.toByte() }),
            "extended.mp3" to TagFixtures.mp3(tag = TagFixtures.id3v2(frame("USLT", uslt(plain), version = 3), extended = true)),
            "encrypted.mp3" to LyricsTagFixtures.mp3(frame("USLT", byteArrayOf(1) + uslt(plain), flags = 0x04)),
            "blank.mp3" to LyricsTagFixtures.mp3(frame("USLT", uslt(" \n "))),
            "comments.flac" to LyricsTagFixtures.flac("TITLE" to "Made-up", "UnsyncedLyrics" to plain, "LYRICS" to lrc),
            "plain.flac" to LyricsTagFixtures.flac("UNSYNCED LYRICS" to plain),
            "id3-first.flac" to TagFixtures.flac(comment = LyricsTagFixtures.vorbisComment("LYRICS" to plain), id3Prefix = TagFixtures.id3v2(frame("USLT", uslt("Made-up other"), version = 3))),
            "vorbis.ogg" to LyricsTagFixtures.oggVorbis("ARTIST" to "Made-up", "LYRICS" to lrc),
            "opus.opus" to LyricsTagFixtures.opus("LYRICS" to plain),
            "long-comment.ogg" to LyricsTagFixtures.oggVorbis("DESCRIPTION" to "x".repeat(70_000), "LYRICS" to plain),
            "plain.m4a" to LyricsTagFixtures.m4a(plain),
            "timed.m4a" to LyricsTagFixtures.m4a(lrc),
            "book.m4b" to LyricsTagFixtures.m4a(plain),
        ) + TagFixtures.edges().mapKeys { (name, _) -> "edge-$name" }
}
