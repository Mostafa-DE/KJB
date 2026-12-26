package app.lyrify.tags

import okio.Buffer
import kotlin.io.encoding.Base64
import kotlin.random.Random

/**
 * Small song files built in code, in the shape of each format KJB changes: a tag block in the format's own place and
 * made-up audio data (random bytes after a valid frame start), so the payload hash and the writer can be tested on the
 * JVM. Not playable; the device tests use real encoded fixtures.
 */
object TagFixtures {
    /** A PNG of one pixel. */
    val PNG: ByteArray = Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")

    /** MPEG-1 Layer III, 128 kbps, 44.1 kHz, no padding: a 417-byte frame. */
    private val MP3_FRAME_HEADER = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
    const val MP3_FRAME_BYTES: Int = 417

    /** [frames] MP3 frames of made-up audio, the same for the same [seed]. */
    fun mp3Audio(frames: Int = 12, seed: Int = 1): ByteArray {
        val random = Random(seed)
        val out = Buffer()
        repeat(frames) {
            out.write(MP3_FRAME_HEADER)
            out.write(random.nextBytes(MP3_FRAME_BYTES - MP3_FRAME_HEADER.size))
        }
        return out.readByteArray()
    }

    /**
     * A first MP3 frame holding an Xing or Info header ([id]) with the fields [flags] names, then the LAME tag of [encoder]
     * with [delay] and [padding] in samples; [header] and [sideInfo] set the MPEG version and the channels. Filled with
     * 7s and 3s, so a read at the wrong place gets other numbers.
     */
    fun lameFrame(delay: Int, padding: Int, encoder: String = "LAME3.100", id: String = "Info", flags: Int = 0x0F, header: ByteArray = MP3_FRAME_HEADER, sideInfo: Int = 32): ByteArray {
        val out = Buffer().write(header).write(ByteArray(sideInfo)).writeUtf8(id).writeInt(flags)
        listOf(0x01 to 4, 0x02 to 4, 0x04 to 100, 0x08 to 4).forEach { (flag, bytes) -> if (flags and flag != 0) out.write(ByteArray(bytes) { 7 }) }
        out.writeUtf8(encoder.padEnd(9).take(9)).write(ByteArray(12) { 3 })
        out.writeByte(delay shr 4).writeByte((delay and 0x0F) shl 4 or (padding shr 8)).writeByte(padding and 0xFF)
        return out.readByteArray().copyOf(MP3_FRAME_BYTES)
    }

    /** An ID3v2 tag ([version] 2.2, 2.3 or 2.4) holding [body] (any bytes) and [padding] zeros; [extended] adds 2.3's extended header. */
    fun id3v2(body: ByteArray, version: Int = 3, padding: Int = 0, footer: Boolean = false, extended: Boolean = false): ByteArray {
        val extendedHeader = if (extended) byteArrayOf(0, 0, 0, 6, 0, 0, 0, 0, 0, 0) else ByteArray(0)
        val size = extendedHeader.size + body.size + padding
        val out = Buffer()
        out.write("ID3".encodeToByteArray())
        out.write(byteArrayOf(version.toByte(), 0, ((if (footer) 0x10 else 0) or (if (extended) 0x40 else 0)).toByte()))
        out.write(syncsafe(size))
        out.write(extendedHeader)
        out.write(body)
        out.write(ByteArray(padding))
        if (footer) {
            out.write("3DI".encodeToByteArray())
            out.write(byteArrayOf(version.toByte(), 0, 0x10))
            out.write(syncsafe(size))
        }
        return out.readByteArray()
    }

    /** A chunk of a WAV ([little]) or an AIFF, padded to an even length. */
    fun chunk(name: String, body: ByteArray, little: Boolean): ByteArray = Buffer().writeUtf8(name)
        .run { if (little) writeIntLe(body.size) else writeInt(body.size) }.write(body).write(ByteArray(body.size % 2)).readByteArray()

    /** A stereo WAV of [bits] with a [title] before its sound and [id3] after it. */
    fun wav(title: String = "Paper Lantern", audio: ByteArray = Random(7).nextBytes(2_001), rate: Int = 44_100, bits: Int = 16, id3: ByteArray = id3v2(title.encodeToByteArray())): ByteArray {
        val format = Buffer().writeShortLe(1).writeShortLe(2).writeIntLe(rate).writeIntLe(rate * bits / 4).writeShortLe(bits / 4).writeShortLe(bits).readByteArray()
        return chunk("RIFF", "WAVE".encodeToByteArray() + chunk("fmt ", format, true) + chunk("LIST", "INFOINAM$title".encodeToByteArray(), true) +
            chunk("data", audio, true) + chunk("id3 ", id3, true), true)
    }

    /** A stereo AIFF of [bits], or AIFC by its [form], with a [title] before its sound and [id3] after it. */
    fun aiff(title: String = "Paper Lantern", audio: ByteArray = Random(7).nextBytes(2_001), form: String = "AIFF", rate: Int = 44_100, bits: Int = 16, id3: ByteArray = id3v2(title.encodeToByteArray())): ByteArray {
        val format = Buffer().writeShort(2).writeInt(audio.size / (bits / 4)).writeShort(bits).writeShort(0x400E).writeShort(rate).write(ByteArray(6)).readByteArray()
        return chunk("FORM", form.encodeToByteArray() + chunk("COMM", format, false) + chunk("NAME", title.encodeToByteArray(), false) +
            chunk("SSND", ByteArray(8) + audio, false) + chunk("ID3 ", id3, false), false)
    }

    /** Raw AAC: made-up sound after an ADTS frame's first bytes, with a [title] before it and one after it. */
    fun aac(title: String = "Paper Lantern", audio: ByteArray = Random(7).nextBytes(2_001)): ByteArray =
        id3v2(title.encodeToByteArray()) + byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte()) + audio + id3v1(title)

    /** A 128-byte ID3v1 tag with [title]. */
    fun id3v1(title: String = "Paper Lantern"): ByteArray =
        ("TAG" + title.padEnd(30, '\u0000')).encodeToByteArray().copyOf(128)

    /** An APEv2 tag (items, then a footer; with [header], a header first) holding text [items] and a binary cover. */
    fun ape(items: Map<String, String>, cover: ByteArray? = null, header: Boolean = false): ByteArray {
        val out = Buffer()
        fun item(key: String, value: ByteArray, binary: Boolean) {
            out.writeIntLe(value.size).writeIntLe(if (binary) 2 else 0)
            out.write(key.encodeToByteArray() + byteArrayOf(0) + value)
        }
        items.forEach { (key, value) -> item(key, value.encodeToByteArray(), binary = false) }
        cover?.let { item("Cover Art (Front)", byteArrayOf(0) + it, binary = true) }
        val count = items.size + if (cover != null) 1 else 0
        val body = out.readByteArray()
        fun frame(isHeader: Boolean): ByteArray = "APETAGEX".encodeToByteArray() +
            Buffer()
                .writeIntLe(2000).writeIntLe(body.size + 32).writeIntLe(count)
                .writeIntLe((if (header) 1 shl 31 else 0) or (if (isHeader) 1 shl 29 else 0)).writeLongLe(0).readByteArray()
        return (if (header) frame(true) else ByteArray(0)) + body + frame(false)
    }

    fun mp3(tag: ByteArray? = id3v2("TIT2 Paper Lantern".encodeToByteArray()), audio: ByteArray = mp3Audio(), v1: ByteArray? = null): ByteArray =
        (tag ?: ByteArray(0)) + audio + (v1 ?: ByteArray(0))

    /** FLAC audio frames: a frame sync, then made-up data. */
    fun flacAudio(bytes: Int = 4_000, seed: Int = 2): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xF8.toByte()) + Random(seed).nextBytes(bytes - 2)

    /** A FLAC file: STREAMINFO, a comment block holding [comment], [picture] bytes if any, [padding] zeros, then [audio]. */
    fun flac(comment: ByteArray = "TITLE=Paper Lantern".encodeToByteArray(), picture: ByteArray? = null, padding: Int = 64, audio: ByteArray = flacAudio(), id3Prefix: ByteArray? = null, v1: ByteArray? = null): ByteArray {
        val blocks = buildList {
            add(0 to ByteArray(34) { 7 })
            add(4 to comment)
            picture?.let { add(6 to it) }
            add(1 to ByteArray(padding))
        }
        val out = Buffer()
        id3Prefix?.let(out::write)
        out.write("fLaC".encodeToByteArray())
        blocks.forEachIndexed { index, (type, body) ->
            val last = if (index == blocks.lastIndex) 0x80 else 0
            out.writeByte(type or last)
            out.write(byteArrayOf((body.size shr 16).toByte(), (body.size shr 8).toByte(), body.size.toByte()))
            out.write(body)
        }
        out.write(audio)
        v1?.let(out::write)
        return out.readByteArray()
    }

    /** A box: its size, its type and [body]. */
    fun box(type: String, vararg body: ByteArray): ByteArray {
        val content = body.fold(ByteArray(0)) { all, part -> all + part }
        // Latin-1, for the ilst's "©nam".
        return Buffer().writeInt(8 + content.size).write(ByteArray(type.length) { type[it].code.toByte() }).write(content).readByteArray()
    }

    private fun fullBox(type: String, body: ByteArray): ByteArray = box(type, ByteArray(4), body)

    /**
     * An M4A file: ftyp, then moov (one track whose chunks are [chunks] bytes each, and an `ilst` holding [tags]) and
     * mdat in [moovFirst] order. With [co64], the chunk offsets are 64-bit. [offsetShift] moves every chunk offset by
     * that many bytes, as a writer that forgot to update them would leave it.
     */
    fun m4a(tags: ByteArray = "Paper Lantern".encodeToByteArray(), audio: ByteArray = Random(3).nextBytes(3_000), chunks: Int = 3, moovFirst: Boolean = true, co64: Boolean = false, offsetShift: Long = 0): ByteArray {
        val ftyp = box("ftyp", "M4A ".encodeToByteArray(), ByteArray(4), "isomM4A ".encodeToByteArray())
        val chunkSize = audio.size / chunks
        fun moov(mdatPayloadAt: Long): ByteArray {
            val offsets = (0 until chunks).map { mdatPayloadAt + it * chunkSize + offsetShift }
            val table = if (co64) {
                fullBox("co64", Buffer().writeInt(chunks).apply { offsets.forEach { writeLong(it) } }.readByteArray())
            } else {
                fullBox("stco", Buffer().writeInt(chunks).apply { offsets.forEach { writeInt(it.toInt()) } }.readByteArray())
            }
            val trak = box("trak", box("mdia", box("minf", box("stbl", table))))
            val udta = box("udta", fullBox("meta", box("ilst", box("©nam", tags))))
            return box("moov", box("mvhd", ByteArray(100)), trak, udta)
        }
        val mdatHeader = 8
        return if (moovFirst) {
            val moovSize = moov(0).size
            ftyp + moov((ftyp.size + moovSize + mdatHeader).toLong()) + box("mdat", audio)
        } else {
            ftyp + box("mdat", audio) + moov((ftyp.size + mdatHeader).toLong())
        }
    }

    /** Ogg packets: Vorbis's three header packets or Opus's two, then audio packets of made-up data. */
    fun vorbisPackets(comment: ByteArray = "Paper Lantern".encodeToByteArray(), audio: List<ByteArray> = audioPackets()): List<ByteArray> =
        listOf(
            byteArrayOf(1) + "vorbis".encodeToByteArray() + ByteArray(23),
            byteArrayOf(3) + "vorbis".encodeToByteArray() + comment,
            byteArrayOf(5) + "vorbis".encodeToByteArray() + Random(4).nextBytes(300),
        ) + audio

    fun opusPackets(comment: ByteArray = "Paper Lantern".encodeToByteArray(), audio: List<ByteArray> = audioPackets()): List<ByteArray> =
        listOf("OpusHead".encodeToByteArray() + ByteArray(11), "OpusTags".encodeToByteArray() + comment) + audio

    fun audioPackets(count: Int = 40, seed: Int = 5): List<ByteArray> {
        val random = Random(seed)
        return List(count) { index -> random.nextBytes(if (index % 7 == 0) 600 else 90) }
    }

    /**
     * An Ogg stream of [packets] in pages: the first packet alone on the first page, the other [headers] header packets
     * from the second page on, then audio from a fresh page, a few packets a page. Sequence numbers count up and each
     * page carries its CRC, as a real stream does, so a bigger header renumbers every page after it.
     */
    fun ogg(packets: List<ByteArray>, headers: Int, serial: Int = 0x1A2B3C4D, secondSerialAt: Int? = null): ByteArray {
        val out = Buffer()
        val groups = listOf(listOf(packets[0]), packets.subList(1, headers)) + packets.drop(headers).chunked(4)
        var sequence = 0
        groups.forEachIndexed { group, contents ->
            // Lacing: each packet as 255s and a last value under 255; more than 255 segments go on to the next page.
            val segments = contents.flatMap { packet ->
                (0..packet.size / 255).map { at -> packet.copyOfRange(at * 255, minOf(packet.size, at * 255 + 255)) }
            }
            val pages = segments.chunked(255)
            pages.forEachIndexed { index, page ->
                val flags = (if (group == 0) 2 else 0) or (if (index > 0) 1 else 0) or (if (group == groups.lastIndex && index == pages.lastIndex) 4 else 0)
                val granule = when {
                    page.last().size == 255 -> -1L
                    group < 2 -> 0L
                    else -> (group - 1) * 3_840L
                }
                val header = Buffer()
                header.write("OggS".encodeToByteArray()).writeByte(0).writeByte(flags).writeLongLe(granule)
                header.writeIntLe(if (secondSerialAt == group - 2) serial + 1 else serial).writeIntLe(sequence++).writeIntLe(0).writeByte(page.size)
                page.forEach { header.writeByte(it.size) }
                val bytes = header.readByteArray() + page.fold(ByteArray(0)) { all, segment -> all + segment }
                val crc = crc(bytes)
                for (i in 0 until 4) bytes[22 + i] = (crc shr (8 * i)).toByte()
                out.write(bytes)
            }
        }
        return out.readByteArray()
    }

    /** The number of pages in Ogg [bytes]. */
    fun oggPages(bytes: ByteArray): Int = (0..bytes.size - 4).count { bytes[it] == 'O'.code.toByte() && bytes.copyOfRange(it, it + 4).contentEquals("OggS".encodeToByteArray()) }

    /**
     * One file for each edge of the payload rules (design 5.8), by name: ID3v2 and ID3v1, ID3v2 unsynchronisation, APE
     * before ID3v1, two mdat boxes, 64-bit offsets, a fragmented M4A, FLAC blocks after an ID3v2 tag, Vorbis comments
     * over several pages, Opus, a second Ogg stream, and a format with no payload.
     */
    fun edges(): Map<String, ByteArray> {
        val title = "TIT2 Paper Lantern".encodeToByteArray()
        return linkedMapOf(
            "id3.mp3" to mp3(id3v2(title, version = 4, padding = 40), mp3Audio(frames = 40), v1 = id3v1()),
            "unsync.mp3" to mp3(id3v2(title).also { it[5] = (it[5].toInt() or 0x80).toByte() }, mp3Audio(frames = 40)),
            "ape.mp3" to mp3(id3v2(title), mp3Audio(frames = 40), v1 = ape(mapOf("Title" to "Paper Lantern", "Artist" to "Kit Calloway")) + id3v1()),
            "two-mdat.m4a" to m4a() + box("mdat", Random(8).nextBytes(500)),
            "co64.m4a" to m4a(moovFirst = false, co64 = true),
            "fragmented.m4a" to m4a() + box("moof", ByteArray(20)),
            "id3.flac" to flac(picture = Random(4).nextBytes(300), id3Prefix = id3v2(title)),
            "vorbis.ogg" to ogg(vorbisPackets(comment = Random(9).nextBytes(70_000)), headers = 3),
            "opus.opus" to ogg(opusPackets(), headers = 2),
            "two-streams.ogg" to ogg(vorbisPackets(), headers = 3, secondSerialAt = 2),
            "notes.wav" to Random(10).nextBytes(5_000),
        )
    }

    private fun syncsafe(size: Int): ByteArray =
        byteArrayOf((size shr 21 and 0x7F).toByte(), (size shr 14 and 0x7F).toByte(), (size shr 7 and 0x7F).toByte(), (size and 0x7F).toByte())

    /** Ogg's CRC-32 (polynomial 0x04C11DB7, no reflection), over a page with its CRC field zero. */
    private fun crc(bytes: ByteArray): Int {
        var crc = 0
        for (byte in bytes) {
            crc = crc xor ((byte.toInt() and 0xFF) shl 24)
            repeat(8) { crc = if (crc and 0x80000000.toInt() != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
        }
        return crc
    }
}
