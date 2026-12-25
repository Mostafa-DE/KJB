package app.lyrify.lyrics

import app.lyrify.tags.TagFixtures
import okio.Buffer

/**
 * Song files holding lyrics in their own tags, built in code: ID3v2 USLT and SYLT frames, Vorbis comments (FLAC, Ogg)
 * and an M4A `©lyr` item, around [TagFixtures]' made-up audio. Made-up words only.
 */
object LyricsTagFixtures {
    /** ID3v2 text encodings. */
    const val LATIN1: Int = 0
    const val UTF16: Int = 1
    const val UTF16BE: Int = 2
    const val UTF8: Int = 3

    /** One ID3v2 frame: its id, its size (syncsafe in 2.4, a plain number in 2.3), [flags] and [body]. */
    fun frame(id: String, body: ByteArray, version: Int = 4, flags: Int = 0): ByteArray {
        val size = if (version == 4) syncsafe(body.size) else Buffer().writeInt(body.size).readByteArray()
        return id.encodeToByteArray() + size + byteArrayOf((flags shr 8).toByte(), flags.toByte()) + body
    }

    /** [bytes] with ID3v2 unsynchronisation: a 0x00 after each 0xFF. */
    fun unsynced(bytes: ByteArray): ByteArray = Buffer().apply { bytes.forEach { writeByte(it.toInt()); if (it == 0xFF.toByte()) writeByte(0) } }.readByteArray()

    /** An ID3v2.2 frame: a three-letter id and a three-byte size. */
    fun frame22(id: String, body: ByteArray): ByteArray =
        id.encodeToByteArray() + byteArrayOf((body.size shr 16).toByte(), (body.size shr 8).toByte(), body.size.toByte()) + body

    /** An ID3v2.2 frame with a front cover, whose [type] is three letters there: JPG or PNG. */
    fun pic22(type: String, image: ByteArray): ByteArray = frame22("PIC", byteArrayOf(0) + type.encodeToByteArray() + byteArrayOf(3, 0) + image)

    /** A USLT body: [encoding], a language, an empty description, then [text]. */
    fun uslt(text: String, encoding: Int = UTF8, description: String = ""): ByteArray =
        byteArrayOf(encoding.toByte()) + "eng".encodeToByteArray() + string(description, encoding, terminated = true) + string(text, encoding, terminated = false)

    /** A TXXX body: [encoding], a [description], then its [values]. */
    fun txxx(description: String, vararg values: String, encoding: Int = UTF8): ByteArray =
        byteArrayOf(encoding.toByte()) + string(description, encoding, terminated = true) +
            values.foldIndexed(ByteArray(0)) { at, all, value -> all + string(value, encoding, terminated = at < values.lastIndex) }

    /**
     * A SYLT body: [encoding], a language, the time format (2 for milliseconds, 1 for MPEG frames), content type 1
     * (lyrics), an empty description, then each line's text and time.
     */
    fun sylt(lines: List<Pair<Long, String>>, encoding: Int = UTF8, format: Int = 2, contentType: Int = 1): ByteArray {
        val out = Buffer()
        out.write(byteArrayOf(encoding.toByte()) + "eng".encodeToByteArray() + byteArrayOf(format.toByte(), contentType.toByte()))
        out.write(string("", encoding, terminated = true))
        lines.forEach { (ms, text) ->
            out.write(string(text, encoding, terminated = true))
            out.writeInt(ms.toInt())
        }
        return out.readByteArray()
    }

    /** An MP3: an ID3v2 tag of [version] holding [frames], with [padding], then made-up audio. */
    fun mp3(vararg frames: ByteArray, version: Int = 4, padding: Int = 32): ByteArray =
        TagFixtures.mp3(tag = TagFixtures.id3v2(frames.fold(ByteArray(0)) { all, frame -> all + frame }, version, padding))

    /** A Vorbis comment: a vendor and `NAME=value` [fields], lengths little-endian. */
    fun vorbisComment(vararg fields: Pair<String, String>): ByteArray {
        val out = Buffer()
        fun field(bytes: ByteArray) {
            out.writeIntLe(bytes.size)
            out.write(bytes)
        }
        field("made-up encoder".encodeToByteArray())
        out.writeIntLe(fields.size)
        fields.forEach { (name, value) -> field("$name=$value".encodeToByteArray()) }
        return out.readByteArray()
    }

    fun flac(vararg fields: Pair<String, String>): ByteArray = TagFixtures.flac(comment = vorbisComment(*fields))

    /** An Ogg Vorbis file whose comment header holds [fields] (and its framing bit). */
    fun oggVorbis(vararg fields: Pair<String, String>): ByteArray =
        TagFixtures.ogg(TagFixtures.vorbisPackets(comment = vorbisComment(*fields) + byteArrayOf(1)), headers = 3)

    /** An Ogg Opus file whose OpusTags hold [fields]. */
    fun opus(vararg fields: Pair<String, String>): ByteArray =
        TagFixtures.ogg(TagFixtures.opusPackets(comment = vorbisComment(*fields)), headers = 2)

    /**
     * An M4A file: ftyp, mdat, then moov (as many encoders leave it at the end) whose `ilst` holds a `©nam` item and a
     * `©lyr` item of [lyrics] (type 1, UTF-8), then [items].
     */
    fun m4a(lyrics: String, vararg items: ByteArray): ByteArray = m4aOf(TagFixtures.box("©lyr", data(lyrics)), *items)

    /** [m4a] with only a `©nam` item before [items]. */
    fun m4aOf(vararg items: ByteArray): ByteArray {
        val ilst = TagFixtures.box("ilst", TagFixtures.box("©nam", data("Made-up Title")), *items)
        val udta = TagFixtures.box("udta", TagFixtures.box("meta", ByteArray(4), TagFixtures.box("hdlr", ByteArray(25)), ilst))
        val ftyp = TagFixtures.box("ftyp", "M4A ".encodeToByteArray(), ByteArray(4), "isomM4A ".encodeToByteArray())
        return ftyp + TagFixtures.box("mdat", ByteArray(2_000) { 3 }) + TagFixtures.box("moov", TagFixtures.box("mvhd", ByteArray(100)), udta)
    }

    /** An M4A's freeform item: its domain, its name and a data box for each of [values]. */
    fun freeform(domain: String, name: String, vararg values: String): ByteArray =
        TagFixtures.box("----", TagFixtures.box("mean", ByteArray(4), domain.encodeToByteArray()), TagFixtures.box("name", ByteArray(4), name.encodeToByteArray()), *values.map(::data).toTypedArray())

    private fun data(text: String): ByteArray = TagFixtures.box("data", Buffer().writeInt(1).writeInt(0).readByteArray(), text.encodeToByteArray())

    /** [text] in ID3v2 [encoding] (UTF-16 with a byte order mark), with its terminator when [terminated]; Latin-1 text only for [LATIN1]. */
    fun string(text: String, encoding: Int, terminated: Boolean): ByteArray {
        val bytes = when (encoding) {
            LATIN1 -> ByteArray(text.length) { text[it].code.toByte() }
            UTF16 -> byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.fold(Buffer()) { out, c -> out.writeShortLe(c.code) }.readByteArray()
            UTF16BE -> text.fold(Buffer()) { out, c -> out.writeShort(c.code) }.readByteArray()
            else -> text.encodeToByteArray()
        }
        val wide = encoding == UTF16 || encoding == UTF16BE
        return if (terminated) bytes + ByteArray(if (wide) 2 else 1) else bytes
    }

    fun syncsafe(size: Int): ByteArray =
        byteArrayOf((size shr 21 and 0x7F).toByte(), (size shr 14 and 0x7F).toByte(), (size shr 7 and 0x7F).toByte(), (size and 0x7F).toByte())
}
