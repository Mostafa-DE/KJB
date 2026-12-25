package app.lyrify.tags

import kotlinx.serialization.Serializable
import okio.Buffer
import okio.Closeable
import okio.FileSystem
import okio.HashingSink
import okio.IOException
import okio.Path
import okio.SYSTEM
import okio.blackholeSink
import okio.use

/** The formats KJB changes: the allowlist. Any other file is "Couldn't change", even one TagLib could open. */
enum class AudioFormat {
    MP3,
    FLAC,
    M4A,
    OGG_VORBIS,
    OPUS,
    ;

    companion object {
        /** The file name extensions of the allowed formats; an `.ogg` or `.opus` file is Vorbis or Opus by its content. */
        val EXTENSIONS: Set<String> = setOf("mp3", "flac", "m4a", "ogg", "opus")
    }
}

/** The audio payload of a song file: what a tag write must never change. */
@Serializable
data class Payload(
    val format: AudioFormat,
    /** SHA-256 (hex) of the audio data alone, as [PayloadHash] defines it per format. */
    val sha256: String,
    /** M4A only: SHA-256 of where each chunk offset points inside the audio data; equal when the offsets stayed valid. */
    val layout: String? = null,
)

/** The start of a song's audio payload, hashed ([PayloadHash.slice]); [whole] when that was all of it. */
data class PayloadSlice(val format: AudioFormat, val sha256: String, val whole: Boolean)

/** An MP3's encoder [delay] and [padding] in samples: what a gapless player trims from its start and its end. */
internal data class Mp3Gapless(val delay: Int, val padding: Int)

/**
 * The one audio payload hash, used by the writer's checks, by Undo and by Duplicates. It covers the audio data only,
 * so a retag never changes it:
 * - MP3: the bytes between the ID3v2 tag (at the start, if any) and an APE tag (if any) or an ID3v1 tag (the last 128
 *   bytes, if any), whichever comes first: the tag writer updates an APE tag an MP3 already has;
 * - FLAC: the bytes after the metadata blocks (and after an ID3v2 tag before them), up to an ID3v1 tag;
 * - M4A: the contents of every `mdat` box, in order. [Payload.layout] records where each `stco`/`co64` chunk offset
 *   points inside them, so a write that left the offsets wrong is caught;
 * - Ogg Vorbis and Opus: each audio packet after the header packets (3 for Vorbis, 2 for Opus) and its length, with
 *   pages, sequence numbers and CRCs left out, since a bigger comment header renumbers the pages.
 *
 * A file that is not a well-formed file of its format (no MPEG frame near the start, a cut metadata block, a chunk
 * offset outside `mdat`, a fragmented M4A, a second Ogg stream) has no payload: KJB never changes it. Blocking; reads
 * only.
 */
object PayloadHash {
    /**
     * [path]'s payload, or null when its format is not allowed or the file is not well formed. A read that fails is null
     * too, or, when [strict], throws (for the tag writer, where an error decides nothing). [active] runs before each read
     * of the file, so a cancelled caller can stop it there.
     */
    fun of(path: Path, strict: Boolean = false, active: () -> Unit = {}): Payload? = of(path.name, { handle(path) }, strict, active)

    /** [of] for the file named [name] that [open] opens. */
    internal fun of(name: String, open: () -> PayloadFile, strict: Boolean = false, active: () -> Unit = {}): Payload? =
        read(name, open, Long.MAX_VALUE, strict, active)?.payload

    /**
     * The first [bytes] of [path]'s audio payload (all of it when shorter), hashed as [of] hashes it, without M4A's
     * chunk layout: equal for two copies of one song whatever their tags, and cheap, since it reads only the start of
     * the audio. Duplicates' prefilter. Null as for [of].
     */
    fun slice(path: Path, bytes: Long): PayloadSlice? = slice(path.name, { handle(path) }, bytes)

    /** [slice] for the file named [name] that [open] opens. */
    internal fun slice(name: String, open: () -> PayloadFile, bytes: Long): PayloadSlice? =
        read(name, open, bytes)?.let { PayloadSlice(it.payload.format, it.payload.sha256, it.whole) }

    /**
     * What tells the WAV, AIFF or raw AAC song named [name] that [open] opens from others by its format and its sound alone,
     * whatever its tags, for the iPhone's import. Never part of [of]: that would change the keys both phones share
     * (ContentKeys) and let the tag writer change these files. Null for another format, a file that is not well formed or one
     * that cannot be read; [active] as for [of].
     */
    internal fun sound(name: String, open: () -> PayloadFile, active: () -> Unit = {}): String? {
        val extension = name.substringAfterLast('.', "").lowercase().takeIf { it in setOf("wav", "aif", "aiff", "aac") } ?: return null
        return try {
            open().use { handle ->
                val file = Reader(handle, active)
                when (extension) {
                    "wav" -> chunks(file, setOf("RIFFWAVE"), mapOf("fmt " to 0, "data" to 0), little = true)
                    "aac" -> {
                        val start = id3v2End(file, 0)
                        val sync = file.read(start, 2)
                        // An ADTS frame starts like an MPEG one, with layer 0.
                        if (sync[0] != 0xFF.toByte() || sync[1].toInt() and 0xF6 != 0xF0) throw Malformed()
                        file.hash(start, apeStart(file, start, id3v1Start(file, start)))
                    }
                    // The sound comes after its offset and block size.
                    else -> chunks(file, setOf("FORMAIFF", "FORMAIFC"), mapOf("COMM" to 0, "SSND" to 8), little = false)
                }
            }
        } catch (_: IOException) {
            null // safe: every byte is read then, and that read tells the error
        } catch (_: Malformed) {
            null
        }
    }

    /**
     * The first chunk of each name in [sound], with its name and length, in the file's order. Malformed without them all, as none
     * of [forms], or with no more in one than the bytes [sound] says come first: a recorder that was cut off leaves a length of 0.
     */
    private fun chunks(file: Reader, forms: Set<String>, sound: Map<String, Int>, little: Boolean): String {
        if ((file.read(0, 4) + file.read(8, 4)).decodeToString() !in forms) throw Malformed()
        val digest = sha256()
        val left = sound.toMutableMap()
        var at = 12L
        while (left.isNotEmpty()) {
            val head = file.read(at, 8)
            val body = at + 8
            val size = Buffer().write(head, 4, Int.SIZE_BYTES).run { if (little) readIntLe() else readInt() }.toLong() and 0xFFFFFFFFL
            if (body + size > file.size) throw Malformed()
            left.remove(head.decodeToString(0, 4))?.let { first ->
                if (size <= first) throw Malformed()
                digest.update(head, 0, head.size)
                file.digest(digest, body, body + size)
            }
            at = body + size + size % 2
        }
        return digest.hex()
    }

    /** A payload hashed up to a limit: [whole] when the limit left nothing out. */
    private class Read(val payload: Payload, val whole: Boolean)

    private fun read(name: String, open: () -> PayloadFile, limit: Long, strict: Boolean = false, active: () -> Unit = {}): Read? {
        val extension = name.substringAfterLast('.', "").lowercase()
        if (extension !in AudioFormat.EXTENSIONS) return null
        return try {
            open().use { handle ->
                val file = Reader(handle, active)
                when (extension) {
                    "mp3" -> mp3(file, limit)
                    "flac" -> flac(file, limit)
                    "m4a" -> m4a(file, limit)
                    else -> ogg(file, limit)
                }
            }
        } catch (e: IOException) {
            if (strict) throw e
            null // safe: the lenient read, DuplicateScan's; the tag engine reads strict
        } catch (_: Malformed) {
            null
        }
    }

    /** [from] to [to] of [file], or its first [limit] bytes. */
    private fun range(file: Reader, format: AudioFormat, from: Long, to: Long, limit: Long): Read {
        val stop = if (to - from > limit) from + limit else to
        return Read(Payload(format, file.hash(from, stop)), stop == to)
    }

    /**
     * The encoder delay and padding of the MP3 at [path], from the LAME tag after the Xing or Info header of its first
     * frame, past bytes before it that only look like a frame start (LAME's, or FFmpeg's "Lavf"/"Lavc", as FFmpeg reads
     * them), as the encoder wrote them: a player adds its own decoder's delay. Null when it has none (it plays untrimmed), is not an MP3, or cannot be read.
     */
    internal fun mp3Gapless(path: Path): Mp3Gapless? {
        if (path.name.substringAfterLast('.', "").lowercase() != "mp3") return null
        return try {
            handle(path).use { handle ->
                val file = Reader(handle)
                val start = id3v2End(file, 0)
                val head = file.read(start, minOf(SYNC_WINDOW, file.size - start).toInt())
                // The first frame start with an Xing or Info header decides, as Media3 reads the first frame only: bytes before
                // the first frame may look like a frame start.
                val xing = (0 until head.size - 3).firstNotNullOfOrNull { at ->
                    val b1 = head[at + 1].toInt() and 0xFF
                    if (!mpegFrameHeader(head, at) || b1 and 0x06 != 0x02) return@firstNotNullOfOrNull null
                    // The header follows the side info: MPEG-1's is longer than MPEG-2's and 2.5's, mono's shorter than stereo's.
                    // A frame's CRC is not counted: LAME writes the header at the same place, where FFmpeg and Media3 read it.
                    val mono = head[at + 3].toInt() and 0xC0 == 0xC0
                    val xing = at + 4 + if (b1 and 0x18 == 0x18) (if (mono) 17 else 32) else (if (mono) 9 else 17)
                    xing.takeIf { it + 8 <= head.size && head.decodeToString(it, it + 4) in XING_IDS }
                } ?: return null
                val flags = Buffer().write(head, xing + 4, Int.SIZE_BYTES).readInt()
                val lame = xing + 8 + XING_FIELDS.sumOf { (flag, bytes) -> if (flags and flag != 0) bytes else 0 }
                val delays = lame + LAME_DELAYS_AT
                if (delays + 3 > head.size || head.decodeToString(lame, lame + 4) !in LAME_ENCODERS) return null
                val bits = (head[delays].toInt() and 0xFF shl 16) or (head[delays + 1].toInt() and 0xFF shl 8) or (head[delays + 2].toInt() and 0xFF)
                Mp3Gapless(bits shr 12, bits and 0xFFF)
            }
        } catch (_: IOException) {
            null // safe: a song that cannot be read plays untrimmed, and the player tells its own read error
        } catch (_: Malformed) {
            null
        }
    }

    /** SHA-256 (hex) of every byte of the file at [path]. */
    fun fileSha256(path: Path): String = fileHash(path).second

    /** The file at [path] in [files] as the iPhone reads it, through Okio. */
    internal fun handle(path: Path, files: FileSystem = FileSystem.SYSTEM): PayloadFile = files.openReadOnly(path).let { handle ->
        object : PayloadFile {
            override fun size(): Long = handle.size()

            override fun read(at: Long, into: ByteArray, offset: Int, length: Int): Int = handle.read(at, into, offset, length)

            override fun close() = handle.close()
        }
    }

    /**
     * The length of the file at [path] and the SHA-256 (hex) of all its bytes, both from one descriptor (its `fstat`, and
     * reads through it). Throws when it can't be read, or ends before that length.
     */
    fun fileHash(path: Path): Pair<Long, String> = fileHash(handle(path))

    /** [fileHash] of the open [handle], which it closes. */
    internal fun fileHash(handle: PayloadFile): Pair<Long, String> = handle.use {
        val file = Reader(handle)
        val digest = sha256()
        try {
            file.digest(digest, 0, file.size)
        } catch (_: Malformed) {
            throw IOException("file ended early")
        }
        file.size to digest.hex()
    }

    private fun mp3(file: Reader, limit: Long): Read {
        val start = id3v2End(file, 0)
        val end = apeStart(file, start, id3v1Start(file, start))
        // Real MPEG audio starts with a frame header within the first bytes after the tag.
        val head = file.read(start, minOf(SYNC_WINDOW, end - start).toInt())
        val synced = (0 until head.size - 3).any { mpegFrameHeader(head, it) }
        if (!synced) throw Malformed()
        return range(file, AudioFormat.MP3, start, end, limit)
    }

    private fun flac(file: Reader, limit: Long): Read {
        var at = id3v2End(file, 0)
        if (!file.read(at, 4).contentEquals(FLAC_MAGIC)) throw Malformed()
        at += 4
        var first = true
        while (true) {
            val header = file.read(at, 4)
            val type = header[0].toInt() and 0x7F
            if (first && type != STREAMINFO) throw Malformed()
            first = false
            at += 4 + ((header[1].toInt() and 0xFF) shl 16 or (header[2].toInt() and 0xFF shl 8) or (header[3].toInt() and 0xFF))
            if (at > file.size) throw Malformed()
            if (header[0].toInt() and 0x80 != 0) break
        }
        val end = id3v1Start(file, at)
        val sync = file.read(at, 2)
        if (sync[0] != 0xFF.toByte() || sync[1].toInt() and 0xFE != 0xF8) throw Malformed()
        return range(file, AudioFormat.FLAC, at, end, limit)
    }

    private class Box(val type: String, val start: Long, val bodyStart: Long, val end: Long)

    /** The boxes from [from] to [to], one level; a size that runs past [to] makes the file malformed. */
    private fun boxes(file: Reader, from: Long, to: Long): List<Box> = buildList {
        var at = from
        while (at < to) {
            if (to - at < 8) throw Malformed()
            val size32 = Buffer().write(file.read(at, 4)).readInt().toLong() and 0xFFFFFFFFL
            // ISO 8859-1: each byte the character of its value.
            val type = file.read(at + 4, 4).let { bytes -> CharArray(bytes.size) { (bytes[it].toInt() and 0xFF).toChar() }.concatToString() }
            val (bodyStart, size) = when (size32) {
                0L -> at + 8 to to - at
                1L -> at + 16 to Buffer().write(file.read(at + 8, 8)).readLong()
                else -> at + 8 to size32
            }
            if (size < bodyStart - at || at + size > to) throw Malformed()
            add(Box(type, at, bodyStart, at + size))
            at += size
        }
    }

    private fun m4a(file: Reader, limit: Long): Read {
        val top = boxes(file, 0, file.size)
        if (top.firstOrNull()?.type != "ftyp" || top.any { it.type == "moof" }) throw Malformed()
        val moov = top.singleOrNull { it.type == "moov" } ?: throw Malformed()
        val mdats = top.filter { it.type == "mdat" }
        if (mdats.isEmpty()) throw Malformed()

        val audio = sha256()
        var left = limit
        for (mdat in mdats) {
            val take = minOf(mdat.end - mdat.bodyStart, left)
            file.digest(audio, mdat.bodyStart, mdat.bodyStart + take)
            left -= take
        }
        // A slice: the start of the audio, without the chunk layout.
        if (mdats.sumOf { it.end - it.bodyStart } > limit) return Read(Payload(AudioFormat.M4A, audio.hex()), whole = false)

        // Each chunk offset as a place in the audio data: the mdat bodies one after another.
        val layout = sha256()
        val tables = mutableListOf<Box>()
        fun walk(box: Box) {
            when (box.type) {
                "moov", "trak", "mdia", "minf", "stbl" -> boxes(file, box.bodyStart, box.end).forEach(::walk)
                "stco", "co64" -> tables += box
            }
        }
        walk(moov)
        if (tables.isEmpty()) throw Malformed()
        tables.forEach { table ->
            val wide = table.type == "co64"
            val count = Buffer().write(file.read(table.bodyStart + 4, 4)).readInt().toLong() and 0xFFFFFFFFL
            val width = if (wide) 8 else 4
            if (table.bodyStart + 8 + count * width > table.end) throw Malformed()
            val entries = Buffer().write(file.read(table.bodyStart + 8, (count * width).toInt()))
            layout.update(count)
            repeat(count.toInt()) {
                val offset = if (wide) entries.readLong() else entries.readInt().toLong() and 0xFFFFFFFFL
                var before = 0L
                val place = mdats.firstNotNullOfOrNull { mdat ->
                    (if (offset >= mdat.bodyStart && offset < mdat.end) before + offset - mdat.bodyStart else null).also { before += mdat.end - mdat.bodyStart }
                } ?: throw Malformed()
                layout.update(place)
            }
        }
        return Read(Payload(AudioFormat.M4A, audio.hex(), layout.hex()), whole = true)
    }

    private fun ogg(file: Reader, limit: Long): Read {
        val digest = sha256()
        var digested = 0L
        var format: AudioFormat? = null
        var headers = Int.MAX_VALUE
        var serial: Int? = null
        var packet = 0
        var packetLength = 0L
        var at = 0L
        while (at < file.size) {
            val header = file.read(at, 27)
            if (!header.copyOf(4).contentEquals(OGG_MAGIC) || header[4].toInt() != 0) throw Malformed()
            val pageSerial = intLe(header, 14)
            if (serial != null && pageSerial != serial) throw Malformed()
            serial = pageSerial
            val lacing = file.read(at + 27, header[26].toInt() and 0xFF)
            val body = file.read(at + 27 + lacing.size, lacing.sumOf { it.toInt() and 0xFF })
            var offset = 0
            for (value in lacing) {
                val length = value.toInt() and 0xFF
                if (packet == 0 && packetLength == 0L) {
                    // The first packet names the codec, and so how many header packets come before the audio.
                    val start = body.copyOfRange(offset, minOf(body.size, offset + 8))
                    when {
                        start.size >= 7 && start.copyOf(7).contentEquals(VORBIS_ID) -> format = AudioFormat.OGG_VORBIS.also { headers = 3 }
                        start.contentEquals(OPUS_ID) -> format = AudioFormat.OPUS.also { headers = 2 }
                        else -> throw Malformed()
                    }
                }
                if (packet >= headers) {
                    // A slice ends inside the audio: what was read so far.
                    if (length > limit - digested) {
                        digest.update(body, offset, (limit - digested).toInt())
                        return Read(Payload(checkNotNull(format), digest.hex()), whole = false)
                    }
                    digest.update(body, offset, length)
                    digested += length
                }
                packetLength += length
                offset += length
                if (length < 255) {
                    if (packet >= headers) digest.update(packetLength)
                    packet++
                    packetLength = 0
                }
            }
            at += 27 + lacing.size + body.size
        }
        if (format == null || packet <= headers || packetLength != 0L) throw Malformed()
        return Read(Payload(format, digest.hex()), whole = true)
    }

    /** Where the ID3v2 tag at [at] ends (with its footer), or [at] when there is none. */
    private fun id3v2End(file: Reader, at: Long): Long {
        if (file.size - at < 10) return at
        val header = file.read(at, 10)
        if (!header.copyOf(3).contentEquals(ID3_MAGIC) || header[3] !in 2..4) return at
        val size = (6..9).fold(0L) { sum, i ->
            val byte = header[i].toInt()
            if (byte and 0x80 != 0) throw Malformed()
            (sum shl 7) or byte.toLong()
        }
        val end = at + 10 + size + if (header[5].toInt() and 0x10 != 0) 10 else 0
        if (end > file.size) throw Malformed()
        return end
    }

    /** Where an ID3v1 tag at the end starts, if there is one after [after]; else the file's size. */
    private fun id3v1Start(file: Reader, after: Long): Long {
        val start = file.size - ID3V1_BYTES
        return if (start >= after && file.read(start, 3).contentEquals(ID3V1_MAGIC)) start else file.size
    }

    /**
     * Where an APE tag ending at [end] starts (with its header, if it has one), or [end] when no whole tag ends there: the
     * footer, a header where the footer says one is (with the same version, size and count), and exactly the items the
     * footer counts, filling the space between. Anything less is audio: a footer alone never cuts the payload short.
     */
    private fun apeStart(file: Reader, after: Long, end: Long): Long {
        if (end - after < APE_FOOTER_BYTES) return end
        val footer = file.read(end - APE_FOOTER_BYTES, APE_FOOTER_BYTES.toInt())
        if (!footer.copyOf(8).contentEquals(APE_MAGIC)) return end
        val version = intLe(footer, 8)
        val size = intLe(footer, 12).toLong() and 0xFFFFFFFFL
        val count = intLe(footer, 16).toLong() and 0xFFFFFFFFL
        val flags = intLe(footer, 20)
        if (version != 1000 && version != 2000) return end
        // The footer's own flags never say "this is the header".
        if (flags and APE_IS_HEADER != 0) return end
        if (size < APE_FOOTER_BYTES || size > end - after || count > (size - APE_FOOTER_BYTES) / APE_MIN_ITEM_BYTES) return end
        val items = end - size
        val header = version == 2000 && flags and APE_HAS_HEADER != 0
        val start = items - if (header) APE_FOOTER_BYTES else 0
        if (start < after) return end
        if (header) {
            val head = file.read(start, APE_FOOTER_BYTES.toInt())
            val same = head.copyOf(8).contentEquals(APE_MAGIC) && intLe(head, 8) == version &&
                (intLe(head, 12).toLong() and 0xFFFFFFFFL) == size && (intLe(head, 16).toLong() and 0xFFFFFFFFL) == count &&
                intLe(head, 20) and APE_IS_HEADER != 0
            if (!same) return end
        }
        // Each item: value size and flags (8 bytes), a key of 2 to 255 printable ASCII characters, a 0, the value.
        val itemsEnd = end - APE_FOOTER_BYTES
        var at = items
        repeat(count.toInt()) {
            if (at + APE_MIN_ITEM_BYTES > itemsEnd) return end
            val valueSize = intLe(file.read(at, 4), 0).toLong() and 0xFFFFFFFFL
            val key = file.read(at + 8, minOf(APE_MAX_KEY + 1L, itemsEnd - at - 8).toInt())
            val keyLength = key.indexOf(0.toByte())
            if (keyLength < 2 || key.take(keyLength).any { it < 0x20 || it > 0x7E }) return end
            at += 8 + keyLength + 1 + valueSize
            if (at > itemsEnd) return end
        }
        return if (at == itemsEnd) start else end
    }

    /** An MPEG audio frame header at [at]: the sync, and no reserved version, layer, bitrate or sample rate. */
    private fun mpegFrameHeader(bytes: ByteArray, at: Int): Boolean {
        val b1 = bytes[at + 1].toInt() and 0xFF
        val b2 = bytes[at + 2].toInt() and 0xFF
        return bytes[at] == 0xFF.toByte() && b1 and 0xE0 == 0xE0 && b1 and 0x18 != 0x08 && b1 and 0x06 != 0 &&
            b2 shr 4 != 0x0F && b2 and 0x0C != 0x0C
    }

    /** Positional reads of one file; reading past its end makes it malformed. */
    private class Reader(private val handle: PayloadFile, private val active: () -> Unit = {}) {
        val size: Long = handle.size()

        fun read(at: Long, length: Int): ByteArray {
            if (length < 0 || at < 0 || at + length > size) throw Malformed()
            active()
            val bytes = ByteArray(length)
            var done = 0
            while (done < length) {
                val read = handle.read(at + done, bytes, done, length - done)
                // A read of nothing would be asked for again forever.
                if (read <= 0) throw Malformed()
                done += read
            }
            return bytes
        }

        fun digest(digest: HashingSink, from: Long, to: Long) {
            val bytes = ByteArray(BUFFER_BYTES)
            var at = from
            while (at < to) {
                active()
                val read = handle.read(at, bytes, 0, minOf(BUFFER_BYTES.toLong(), to - at).toInt())
                if (read <= 0) throw Malformed()
                digest.update(bytes, 0, read)
                at += read
            }
        }

        fun hash(from: Long, to: Long): String {
            if (from >= to) throw Malformed()
            return sha256().also { digest(it, from, to) }.hex()
        }
    }

    /** The file is not a well-formed file of its format. */
    private class Malformed : Exception()

    private fun sha256(): HashingSink = HashingSink.sha256(blackholeSink())

    private fun HashingSink.hex(): String = hash.hex()

    private fun HashingSink.update(bytes: ByteArray, offset: Int, length: Int) = write(Buffer().write(bytes, offset, length), length.toLong())

    /** [value]'s 8 bytes, big-endian. */
    private fun HashingSink.update(value: Long) = write(Buffer().writeLong(value), Long.SIZE_BYTES.toLong())

    /** The little-endian 32-bit integer at [at] in [bytes]. */
    private fun intLe(bytes: ByteArray, at: Int): Int = Buffer().write(bytes, at, Int.SIZE_BYTES).readIntLe()

    private val ID3_MAGIC = "ID3".encodeToByteArray()
    private val ID3V1_MAGIC = "TAG".encodeToByteArray()
    private val FLAC_MAGIC = "fLaC".encodeToByteArray()
    private val OGG_MAGIC = "OggS".encodeToByteArray()
    private val VORBIS_ID = byteArrayOf(1) + "vorbis".encodeToByteArray()
    private val OPUS_ID = "OpusHead".encodeToByteArray()
    private val APE_MAGIC = "APETAGEX".encodeToByteArray()
    private const val APE_FOOTER_BYTES: Long = 32
    private const val APE_HAS_HEADER: Int = 1 shl 31
    private const val APE_IS_HEADER: Int = 1 shl 29

    /** The smallest item: value size and flags, a 2-character key, its 0, an empty value. */
    private const val APE_MIN_ITEM_BYTES: Long = 11
    private const val APE_MAX_KEY: Int = 255
    private const val ID3V1_BYTES: Long = 128
    private const val STREAMINFO: Int = 0

    private val XING_IDS = setOf("Xing", "Info")

    /** The Xing header's optional fields after its flags, each there when its flag is set: frames, bytes, TOC, quality. */
    private val XING_FIELDS = listOf(0x01 to 4, 0x02 to 4, 0x04 to 100, 0x08 to 4)
    private val LAME_ENCODERS = setOf("LAME", "Lavf", "Lavc")

    /** Where the LAME tag's 12-bit delay and 12-bit padding sit, from its encoder name. */
    private const val LAME_DELAYS_AT: Int = 21

    /** How far after the tag the first MPEG frame may start (some encoders leave a little junk). */
    private const val SYNC_WINDOW: Long = 64 * 1024
    private const val BUFFER_BYTES: Int = 64 * 1024
}

/**
 * One open song file, read by position for [PayloadHash]: Okio's FileHandle on the iPhone, a FileChannel on Android, whose
 * file names may hold a `\` that an okio.Path reads as a separator (A6b council r1). Okio 3.18.2's JVM FileHandle also
 * writes over what it read after a short read, so Android never opens one (AndroidFileHandleTest).
 */
internal interface PayloadFile : Closeable {
    fun size(): Long

    /** Up to [length] bytes from [at] into [into] at [offset]: how many it read, or -1 at the end of the file. 0 reads as a broken file, as it would be asked again forever. */
    fun read(at: Long, into: ByteArray, offset: Int, length: Int): Int
}
