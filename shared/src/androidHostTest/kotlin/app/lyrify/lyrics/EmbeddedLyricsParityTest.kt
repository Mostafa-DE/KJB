package app.lyrify.lyrics

import app.lyrify.decodeLatin1
import app.lyrify.decodeUtf16
import app.lyrify.decodeWindows1252
import app.lyrify.decodeWindows1256
import app.lyrify.inflateWithOkio
import app.lyrify.lyrics.LyricsTagFixtures.frame
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.random.Random

/**
 * What EmbeddedLyrics decodes with, against java.nio's charsets and java.util.zip on the same bytes: the iPhone's own
 * decoders (Platform.kt), and Android's through a song file, which reads its lyrics as it did before I4c.
 */
class EmbeddedLyricsParityTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the iPhone's UTF-16 decodes as java nio does, malformed units included`() {
        val single = (0..0xFFFF).map { units(it) } + units(0xD800, 0x41) + units(0xDC00, 0x41)
        val sets = INTERESTING.flatMap { a -> listOf(units(a)) + INTERESTING.flatMap { b -> listOf(units(a, b)) + INTERESTING.map { c -> units(a, b, c) } } }
        val random = Random(4)
        val fuzz = List(20_000) { ByteArray(random.nextInt(17)) { if (random.nextBoolean()) FUZZ_BYTES.random(random) else random.nextInt(256).toByte() } }
        val wrong = (NAMED_UTF16.values + single + sets + fuzz).flatMap { bytes -> listOf(bytes, bytes + 0x41) }.flatMap { bytes ->
            listOf(true, false).mapNotNull { littleEndian ->
                val expected = String(bytes, if (littleEndian) Charsets.UTF_16LE else Charsets.UTF_16BE)
                val actual = decodeUtf16(bytes, littleEndian)
                if (expected == actual) null else "${bytes.toByteString().hex()} ${if (littleEndian) "LE" else "BE"}: ${expected.hexUnits()} != ${actual.hexUnits()}"
            }
        }
        assertEquals("the first of ${wrong.size} byte runs decoded unlike java.nio", emptyList<String>(), wrong.take(10))
    }

    @Test
    fun `the iPhone's Latin-1 decodes as java nio does, 0x80 to 0xFF included`() {
        val all = ByteArray(256) { it.toByte() }
        assertEquals(String(all, Charsets.ISO_8859_1), decodeLatin1(all))
        (0..255).forEach { assertEquals("byte $it", String(byteArrayOf(it.toByte()), Charsets.ISO_8859_1), decodeLatin1(byteArrayOf(it.toByte()))) }
    }

    @Test
    fun `the older Windows code pages of a book's chapter titles decode as java nio does`() {
        val all = ByteArray(256) { it.toByte() }
        assertEquals(String(all, charset("windows-1252")), decodeWindows1252(all))
        assertEquals(String(all, charset("windows-1256")), decodeWindows1256(all))
    }

    @Test
    fun `a USLT frame in each encoding reads as java nio decoded it, byte order mark or not`() {
        NAMED_UTF16.forEach { (name, text) ->
            mapOf(
                "BOM LE" to (1 to byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + swapped(text)),
                "BOM BE" to (1 to byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text),
                "no BOM" to (1 to swapped(text)),
                "UTF-16BE" to (2 to text),
            ).forEach { (order, start) ->
                val (encoding, bytes) = start
                // Encoding, language, an empty description (its two-byte terminator), the text.
                val body = byteArrayOf(encoding.toByte()) + "eng".encodeToByteArray() + byteArrayOf(0, 0) + bytes
                assertEquals("$name, $order", EmbeddedLyrics.fromText(javaUtf16(encoding, bytes).trimEnd('\u0000')), read(body))
            }
        }
        val latin = ByteArray(128) { (0x80 + it).toByte() }
        assertEquals(EmbeddedLyrics.fromText(String(latin, Charsets.ISO_8859_1)), read(byteArrayOf(0) + "eng".encodeToByteArray() + byteArrayOf(0) + latin))
    }

    @Test
    fun `a compressed frame and the iPhone's inflater read as java util zip does, cut short, corrupt or with a preset dictionary`() {
        val body = LyricsTagFixtures.uslt((1..400).joinToString("\n") { "Made-up line $it" })
        val stream = deflate(body)
        val streams = mapOf(
            "whole" to stream,
            "empty" to deflate(ByteArray(0)),
            "at the limit" to deflate(body + ByteArray(MAX_FRAME_BYTES - body.size) { 0x41 }),
            "over the limit" to deflate(body + ByteArray(MAX_FRAME_BYTES + 1 - body.size) { 0x41 }),
            "bytes after the end" to stream + "made-up junk".encodeToByteArray(),
            "preset dictionary" to deflate(body, dictionary = "Made-up line".encodeToByteArray()),
            "window size 64 KiB" to header(0x88) + stream.copyOfRange(2, stream.size),
            "method 7" to header(0x77) + stream.copyOfRange(2, stream.size),
            "nothing" to ByteArray(0),
        ) + (0 until stream.size).associate { "cut to $it" to stream.copyOf(it) } +
            stream.indices.flatMap { i -> listOf(0x01, 0x80, 0xFF).map { flip -> "byte $i ^ $flip" to stream.copyOf().also { it[i] = (it[i].toInt() xor flip).toByte() } } }
        // Nothing inflated is null from java.util.zip's loop and may be empty bytes from Okio: no frame reads either.
        val okio = streams.mapNotNull { (name, bytes) ->
            val expected = javaInflate(bytes)?.takeIf { it.isNotEmpty() }?.toByteString()
            val actual = inflateWithOkio(Buffer().write(bytes), MAX_FRAME_BYTES.toLong())?.takeIf { it.isNotEmpty() }?.toByteString()
            if (expected == actual) null else "$name: ${expected?.size} bytes != ${actual?.size} bytes"
        }
        assertEquals("the first of ${okio.size} streams Okio inflated unlike java.util.zip", emptyList<String>(), okio.take(10))
        // ID3v2.3: the frame's size before inflating, then the stream; the frame as it reads uncompressed is the oracle.
        val wrong = streams.mapNotNull { (name, bytes) ->
            val expected = javaInflate(bytes)?.let { read(it) }
            val actual = read(byteArrayOf(0, 0, 0, 0) + bytes, compressed = true)
            if (expected == actual) null else "$name: ${expected?.words?.length} != ${actual?.words?.length} characters"
        }
        assertEquals("the first of ${wrong.size} streams read unlike java.util.zip inflated them", emptyList<String>(), wrong.take(10))
    }

    /** The JVM can't tell them apart by what they read, and a device's ICU could: so by the source. */
    @Test
    fun `only the iPhone calls its own decoders, and Android keeps the platform's`() {
        val sources = File("src").walkTopDown().filter { it.extension == "kt" && "Test" !in it.relativeTo(File("src")).path.substringBefore('/') }.toList()
        for (decoder in listOf("decodeLatin1", "decodeUtf16", "inflateWithOkio")) {
            assertEquals(decoder, listOf("Platform.ios.kt", "Platform.kt"), sources.filter { decoder in it.readText() }.map { it.name }.sorted())
        }
    }

    private fun read(usltBody: ByteArray, compressed: Boolean = false): TagLyrics? {
        val frame = if (compressed) frame("USLT", usltBody, version = 3, flags = 0x80) else frame("USLT", usltBody, version = 3)
        return EmbeddedLyrics.read(File(folder.newFolder(), "a.mp3").apply { writeBytes(LyricsTagFixtures.mp3(frame, version = 3)) })
    }

    /** A USLT text in ID3v2 [encoding] 1 or 2 as EmbeddedLyrics decoded it before I4c (with no mark, little-endian). */
    private fun javaUtf16(encoding: Int, bytes: ByteArray): String {
        if (encoding == 2) return String(bytes, Charsets.UTF_16BE)
        val bom = bytes.size >= 2 && ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) || (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
        val charset = if (bom && bytes[0] == 0xFE.toByte()) Charsets.UTF_16BE else Charsets.UTF_16LE
        return String(if (bom) bytes.copyOfRange(2, bytes.size) else bytes, charset)
    }

    /** The 16-bit [units], big-endian. */
    private fun units(vararg units: Int): ByteArray = ByteArray(units.size * 2) { (units[it / 2] shr if (it % 2 == 0) 8 else 0).toByte() }

    /** Big-endian [bytes] in little-endian order (an odd last byte stays last). */
    private fun swapped(bytes: ByteArray): ByteArray = ByteArray(bytes.size) { if (it % 2 == 0 && it + 1 < bytes.size) bytes[it + 1] else if (it % 2 == 1) bytes[it - 1] else bytes[it] }

    private fun String.hexUnits(): String = map { "%04X".format(it.code) }.joinToString(" ")

    private fun header(cmf: Int): ByteArray = byteArrayOf(cmf.toByte(), (31 - (cmf shl 8) % 31).toByte())

    private fun deflate(bytes: ByteArray, dictionary: ByteArray? = null): ByteArray {
        val deflater = Deflater().apply { dictionary?.let(::setDictionary); setInput(bytes); finish() }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        return out.toByteArray().also { deflater.end() }
    }

    /** EmbeddedLyrics' inflate before I4c, word for word. */
    private fun javaInflate(data: ByteArray): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (!inflater.finished()) {
                val read = inflater.inflate(buffer)
                if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
                out.write(buffer, 0, read)
                if (out.size() > MAX_FRAME_BYTES) return null
            }
            out.toByteArray()
        } catch (_: DataFormatException) {
            null
        } finally {
            inflater.end()
        }
    }

    private companion object {
        const val MAX_FRAME_BYTES = 512 * 1024

        /** The units around each edge: NUL, ASCII, the surrogates' ends, the byte order marks and U+FFFD. */
        val INTERESTING = listOf(0x0000, 0x0041, 0x00FF, 0xD7FF, 0xD800, 0xDBFF, 0xDC00, 0xDFFF, 0xE000, 0xFEFF, 0xFFFD, 0xFFFE, 0xFFFF)
        val FUZZ_BYTES = listOf(0x00, 0x41, 0xD8, 0xDB, 0xDC, 0xDF, 0xFD, 0xFE, 0xFF).map { it.toByte() }

        /** The lead's cases, big-endian ("BOM" ones keep their mark inside, where java.nio reads it as a character). */
        val NAMED_UTF16: Map<String, ByteArray> = mapOf(
            "plain" to "Made-up line".fold(ByteArray(0)) { all, c -> all + byteArrayOf((c.code shr 8).toByte(), c.code.toByte()) },
            "odd byte count" to byteArrayOf(0, 0x41, 0, 0x42, 0x43),
            "lone high surrogate" to byteArrayOf(0, 0x41, 0xD8.toByte(), 0x3D, 0, 0x42),
            "lone high surrogate at the end" to byteArrayOf(0, 0x41, 0xD8.toByte(), 0x3D),
            "lone low surrogate" to byteArrayOf(0, 0x41, 0xDE.toByte(), 0, 0, 0x42),
            "surrogate pair" to byteArrayOf(0, 0x41, 0xD8.toByte(), 0x3D, 0xDE.toByte(), 0, 0, 0x42),
            "embedded NULs" to byteArrayOf(0, 0x41, 0, 0, 0, 0x42, 0, 0, 0, 0),
            "U+FFFD" to byteArrayOf(0, 0x41, 0xFF.toByte(), 0xFD.toByte(), 0, 0x42),
            "byte order mark inside" to byteArrayOf(0xFE.toByte(), 0xFF.toByte(), 0, 0x41, 0xFF.toByte(), 0xFE.toByte()),
            "Latin-1 range" to (0x80..0xFF).fold(ByteArray(0)) { all, c -> all + byteArrayOf(0, c.toByte()) },
        )
    }
}
