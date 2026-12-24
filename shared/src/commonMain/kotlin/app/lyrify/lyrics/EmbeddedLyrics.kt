package app.lyrify.lyrics

import app.lyrify.audio.ReplayGainTags
import app.lyrify.audio.TagField
import app.lyrify.books.BookState
import app.lyrify.books.Chapter
import app.lyrify.inflate
import app.lyrify.latin1
import app.lyrify.tags.PayloadFile
import app.lyrify.tags.PayloadHash
import app.lyrify.utf16
import okio.Buffer
import okio.IOException
import okio.Path
import okio.use

/** Lyrics a song file holds in its own tags ([EmbeddedLyrics]). Read when needed, never stored or logged. */
sealed interface TagLyrics {
    /** The words a line each, in sung order, without times: what the AI times, and what the views show as plain lyrics. */
    val words: String

    /** Timed lines, as LRC text. */
    data class Synced(val lrc: String) : TagLyrics {
        override val words: String get() = LrcFormat.parseLrclib(lrc).map { it.text }.filter { it.isNotBlank() }.joinToString("\n")
    }

    data class Plain(val text: String) : TagLyrics {
        override val words: String get() = text
    }
}

/**
 * The lyrics a song file holds in its own tags: an MP3's ID3v2 SYLT (synced) and USLT frames, the LYRICS and
 * UNSYNCEDLYRICS Vorbis comments of FLAC, Ogg Vorbis and Opus, and an M4A's `©lyr` item. Synced lyrics win (a SYLT
 * frame timed in milliseconds, or any of the others holding timed LRC lines), then plain ones, each in the order the
 * tag has them. Only the formats KJB knows, by the file's extension, as [app.lyrify.tags.PayloadHash] reads them.
 *
 * The file is opened read-only and never changed; only the tag's headers and the texts asked for are read, never a
 * cover. Null for no lyrics, a file that cannot be read, or one not well formed. Blocking. Android reads by java.io.File
 * (EmbeddedLyrics.android.kt), the iPhone by [Path].
 */
object EmbeddedLyrics {
    fun read(path: Path): TagLyrics? = read(path.name) { PayloadHash.handle(path) }

    /** The lyrics of the file named [name] that [open] opens. */
    internal fun read(name: String, open: () -> PayloadFile): TagLyrics? = try {
        readOrThrow(name, open)
    } catch (_: IOException) {
        null
    }

    /** [read], but a file that cannot be read now throws its IOException, told apart from one without lyrics. Blocking. */
    @Throws(IOException::class)
    internal fun readOrThrow(name: String, open: () -> PayloadFile): TagLyrics? = try {
        open().use { handle ->
            val reader = Reader(handle)
            var synced: TagLyrics? = null
            var plain: TagLyrics? = null
            /** Keeps the first lyrics of each kind only, as a small file can hold gigabytes of them, compressed. */
            fun keep(read: () -> TagLyrics?): Nothing? {
                if (!app.lyrify.mutant(9) && synced != null) return null
                val lyrics = read()
                if (lyrics is TagLyrics.Synced) synced = lyrics else plain = if (app.lyrify.mutant(10)) lyrics ?: plain else plain ?: lyrics
                return null
            }
            var left = MAX_LYRICS
            /**
             * Frames past the first 4 MB of lyrics aren't unpacked, as that alone would take minutes. One that gives nothing
             * counts as the largest there is, since it may have been unpacked that far.
             */
            fun frame(id: String, data: () -> ByteArray?): Nothing? = keep {
                if (left <= 0) return@keep null
                lyricsFrame(id) { data().also { left -= if (app.lyrify.mutant(11)) 0L else it?.size?.toLong() ?: if (app.lyrify.mutant(12)) 0L else MAX_FRAME_BYTES } }
            }
            fun field(name: String, value: String): Nothing? = keep { lyricsField(name, value) }
            // Walked to the end even so: a file broken further on has no lyrics.
            when (name.substringAfterLast('.', "").lowercase()) {
                "mp3" -> id3(reader, 0, ::frame)
                "flac" -> {
                    id3(reader, 0, ::frame)
                    flac(reader, ::field)
                }
                "m4a" -> keep { m4a(reader) }
                "ogg", "opus" -> ogg(reader, ::field)
            }
            synced ?: plain
        }
    } catch (_: Malformed) {
        null
    }

    /**
     * The ReplayGain tags of the song at [path], for the iPhone (Media3 reads Android's): ID3v2 TXXX frames, Vorbis
     * comments and MP4 freeform items, by [ReplayGainTags]' rules. A FLAC's comments come before an ID3v2 tag's frames, as
     * Media3 lists them, and a compressed frame gives none, as Media3 1.11.1 skips it (Id3Decoder.decodeFrame). None for a file
     * that cannot be read or is not well formed. Blocking.
     */
    fun replayGain(path: Path): ReplayGainTags = try {
        PayloadHash.handle(path).use { handle ->
            val reader = Reader(handle)
            var kept = 0
            /** A field [ReplayGainTags] reads; the others and those past [MAX_GAIN_FIELDS] aren't held in memory. */
            fun field(name: String, vorbis: Boolean, value: () -> String?): TagField? {
                if (kept == MAX_GAIN_FIELDS || !ReplayGainTags.reads(name)) return null
                return value()?.takeIf { it.length <= ReplayGainTags.MAX_VALUE_CHARS }?.let { TagField(name, it, vorbis) }?.also { if (!app.lyrify.mutant(13)) kept++ }
            }
            fun frame(id: String, data: () -> ByteArray?): TagField? = userText(id, data, ::field)
            fun comment(name: String, value: String): TagField? = field(name, vorbis = true) { value }
            ReplayGainTags.from(
                when (path.name.substringAfterLast('.', "").lowercase()) {
                    "mp3" -> id3(reader, 0, ::frame, unpack = app.lyrify.mutant(15))
                    "flac" -> flac(reader, ::comment) + id3(reader, 0, ::frame, unpack = false)
                    "m4a", "m4b" -> freeform(reader, ::field)
                    "ogg", "opus" -> ogg(reader, ::comment)
                    else -> emptyList()
                },
            )
        }
    } catch (_: IOException) {
        ReplayGainTags.NONE
    } catch (_: Malformed) {
        ReplayGainTags.NONE
    }

    /**
     * The front cover of the FLAC file at [path], or its first other picture, for the iPhone, whose AVFoundation gives a
     * FLAC's comments but not its pictures. Null for none, another format, or a file that cannot be read. Blocking.
     */
    fun flacPicture(path: Path): ByteArray? = try {
        PayloadHash.handle(path).use { handle ->
            val file = Reader(handle)
            var other: ByteArray? = null
            for ((at, length) in flacBlocks(file, FLAC_PICTURE)) {
                if (length > MAX_PICTURE_BYTES) continue
                val (kind, image) = flacImage(file.read(at, length)) ?: continue
                if (kind == FRONT_COVER && !app.lyrify.mutant(25)) return@use image
                if (other == null || app.lyrify.mutant(26)) other = image
            }
            other
        }
    } catch (_: IOException) {
        null
    } catch (_: Malformed) {
        null
    }

    /** A FLAC picture [block]'s kind and image; null for a file icon, one that is no image (a link), an empty one or one not well formed. */
    private fun flacImage(block: ByteArray): Pair<Int, ByteArray>? = try {
        // Its kind, its type and description after their lengths, its size and colours in 16 bytes, then the image.
        val buffer = Buffer().write(block)
        fun length(): Long = buffer.readInt().toLong().let { if (app.lyrify.mutant(23)) it else it and 0xFFFFFFFFL }.also { if (!app.lyrify.mutant(24) && it > buffer.size) throw Malformed() }
        val kind = buffer.readInt()
        val type = buffer.readUtf8(length())
        buffer.skip(length())
        buffer.skip(16)
        val image = buffer.readByteArray(length())
        (kind to image).takeUnless { (kind in FILE_ICONS && !app.lyrify.mutant(27)) || ((type.isNotEmpty() || app.lyrify.mutant(28)) && !type.startsWith("image/", ignoreCase = !app.lyrify.mutant(29)) && !app.lyrify.mutant(30)) || (image.isEmpty() && !app.lyrify.mutant(31)) }
    } catch (_: IOException) {
        null
    } catch (_: Malformed) {
        null
    }

    /**
     * The chapters of the ID3v2 tag [file] starts with, for the iPhone (Media3 reads Android's): its CHAP frames with their
     * TIT2 titles, in the order the root CTOC lists them, the others after; compressed frames are skipped, as Media3 1.11.1
     * does. None without a tag, or when it is not well formed. Blocking.
     */
    @Throws(IOException::class)
    internal fun id3Chapters(file: PayloadFile): List<Chapter> = try {
        val reader = Reader(file)
        val chapters = ArrayList<Pair<String, Chapter>>()
        var listed: List<String>? = null
        fun frame(id: String, data: () -> ByteArray?): Nothing? {
            when {
                id == "CHAP" && (chapters.size < BookState.MAX_CHAPTERS || app.lyrify.mutant(66)) -> data()?.let { chapter(it, major = reader.read(3, 1)[0].toInt()) }?.let(chapters::add)
                id == "CTOC" && listed == null -> listed = data()?.let(::rootTable)
            }
            return null
        }
        id3(reader, 0, ::frame, unpack = app.lyrify.mutant(67), limit = if (app.lyrify.mutant(68)) MAX_FRAME_BYTES else MAX_CHAPTER_BYTES)
        chapters.sortedBy { (id, _) -> if (app.lyrify.mutant(69)) 0 else listed?.lastIndexOf(id)?.takeIf { it >= 0 || app.lyrify.mutant(70) } ?: Int.MAX_VALUE }.map { (_, chapter) -> chapter }
    } catch (_: Malformed) {
        emptyList()
    }

    /** [text] as lyrics: synced when it has timed lines with words, plain otherwise; null when blank. */
    internal fun fromText(text: String): TagLyrics? {
        val tidy = text.replace("\r\n", "\n").replace('\r', '\n').trim { it.isWhitespace() || it == '\u0000' }
        val lines = LrcFormat.parseLrclib(tidy)
        return when {
            tidy.isEmpty() -> null
            lines.any { it.text.isNotBlank() } -> synced(tidy, lines)
            else -> TagLyrics.Plain(tidy)
        }
    }

    /** LRC [text] and its [lines] as lyrics; null when a line's words, once for each of its times, come to gigabytes. */
    private fun synced(text: String, lines: List<LrcLine> = LrcFormat.parseLrclib(text)): TagLyrics? =
        TagLyrics.Synced(text).takeIf { app.lyrify.mutant(19) || lines.sumOf { it.text.length.toLong() } <= MAX_LYRICS }

    // ID3v2

    /** What [read] makes of the frames of the ID3v2 tag at [at], in order, compressed ones only when [unpack], none over [limit]; none without a tag there. */
    private fun <T : Any> id3(file: Reader, at: Long, read: (id: String, data: () -> ByteArray?) -> T?, unpack: Boolean = !app.lyrify.mutant(16), limit: Long = MAX_FRAME_BYTES): List<T> {
        if (file.size - at < ID3_HEADER) return emptyList()
        val header = file.read(at, ID3_HEADER)
        if (!header.startsWith(ID3_MAGIC)) return emptyList()
        val major = header[3].toInt()
        val size = syncsafe(header, 6)
        if (major !in 2..4 || size == null || at + ID3_HEADER + size > file.size) return emptyList()
        val flags = header[5].toInt()
        val wholeUnsync = flags and TAG_UNSYNC != 0
        // Before 2.4, unsynchronisation covers the whole tag, frame headers too: it is undone in memory first.
        if (wholeUnsync && major < 4) {
            if (size > MAX_UNSYNCED_TAG) return emptyList()
            val bytes = resync(file.read(at + ID3_HEADER, size.toInt()))
            return frames(ArraySource(bytes), 0, bytes.size.toLong(), major, flags, read, unpack, limit)
        }
        return frames(file, at + ID3_HEADER, at + ID3_HEADER + size, major, flags, read, unpack, limit)
    }

    /**
     * What [read] makes of the frames of [source] from [start] to [end], by their id and their data, which is read only when
     * asked for (null for a frame over [limit], encrypted, broken, or compressed unless [unpack]); reading stops at the padding or a
     * frame that does not fit.
     */
    private fun <T : Any> frames(source: Source, start: Long, end: Long, major: Int, flags: Int, read: (id: String, data: () -> ByteArray?) -> T?, unpack: Boolean, limit: Long): List<T> {
        var at = start
        if (major >= 3 && flags and TAG_EXTENDED != 0 && end - at >= 4) {
            val extended = source.read(at, 4)
            at += if (major == 4) syncsafe(extended, 0) ?: return emptyList() else int32(extended, 0) + 4
        }
        val idLength = if (major == 2) 3 else 4
        val headerLength = if (major == 2) 6 else 10
        val found = ArrayList<T>()
        while (at + headerLength <= end) {
            val head = source.read(at, headerLength)
            val id = latin1(head.copyOf(idLength))
            if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) break
            val size = when (major) {
                2 -> int24(head, 3)
                // iTunes once wrote 2.4 sizes as plain numbers: a byte with its top bit set says so.
                4 -> syncsafe(head, 4) ?: int32(head, 4)
                else -> int32(head, 4)
            }
            val bodyAt = at + headerLength
            if (size < 0 || bodyAt + size > end) break
            val format = if (major == 2) 0 else head[9].toInt() and 0xFF
            read(id) {
                if (size > limit) null else frameData(source.read(bodyAt, size.toInt()), major, format, wholeUnsync = flags and TAG_UNSYNC != 0, unpack)
            }?.let(found::add)
            at = bodyAt + size
        }
        return found
    }

    /** A frame's data, its extra header bytes, unsynchronisation and compression undone; null when encrypted, broken, or compressed unless [unpack]. */
    private fun frameData(body: ByteArray, major: Int, format: Int, wholeUnsync: Boolean, unpack: Boolean): ByteArray? {
        var offset = 0
        val compressed: Boolean
        var unsync = false
        when (major) {
            3 -> {
                compressed = format and 0x80 != 0
                if (compressed) offset += 4
                if (format and 0x40 != 0) return null
                if (format and 0x20 != 0) offset += 1
            }
            4 -> {
                compressed = format and 0x08 != 0
                if (format and 0x40 != 0) offset += 1
                if (format and 0x04 != 0) return null
                if (format and 0x01 != 0) offset += 4
                unsync = format and 0x02 != 0 || wholeUnsync
            }
            else -> compressed = false
        }
        if (offset > body.size || (compressed && !unpack)) return null
        val data = body.copyOfRange(offset, body.size).let { if (unsync) resync(it) else it }
        return if (compressed) inflate(data, MAX_FRAME_BYTES) else data
    }

    private fun lyricsFrame(id: String, data: () -> ByteArray?): TagLyrics? = when (id) {
        "USLT", "ULT" -> data()?.let(::uslt)
        "SYLT", "SLT" -> data()?.let(::sylt)
        else -> null
    }

    /** TXXX (2.2's TXX): encoding, a description, then the values, of which the first counts. */
    private fun userText(id: String, data: () -> ByteArray?, field: (name: String, vorbis: Boolean, value: () -> String?) -> TagField?): TagField? {
        if (id != "TXXX" && id != "TXX") return null
        val body = data()?.takeIf { it.isNotEmpty() } ?: return null
        val strings = Strings(body[0].toInt(), body, bigEndianUnmarked = !app.lyrify.mutant(17))
        strings.at = 1
        return field(strings.next() ?: return null, false) { strings.next() }
    }

    /**
     * CHAP: the chapter's id, its start and end in ms, two byte offsets, then frames of its own, of which the first TIT2 is
     * its title. Null for one that ends before it starts, as Media3 leaves it out.
     */
    private fun chapter(data: ByteArray, major: Int): Pair<String, Chapter>? {
        val strings = Strings(LATIN1, data)
        val id = strings.next() ?: return null
        val inside = strings.at + 16
        if (!app.lyrify.mutant(71) && inside > data.size) return null
        val start = int32(data, strings.at).toInt()
        val end = int32(data, strings.at + 4).toInt()
        if (!app.lyrify.mutant(72) && start > end) return null
        var titled = false
        var title: String? = null
        fun frame(kind: String, text: () -> ByteArray?): Nothing? {
            if ((titled && !app.lyrify.mutant(73)) || kind != "TIT2") return null
            // Media3 passes over a title it can't read or that is empty.
            val body = text()?.takeIf { it.isNotEmpty() } ?: return null
            titled = true
            title = Strings(body[0].toInt(), body, bigEndianUnmarked = true).apply { at = 1 }.next()
            return null
        }
        frames(ArraySource(data), inside.toLong(), data.size.toLong(), major, flags = 0, ::frame, unpack = app.lyrify.mutant(74), MAX_FRAME_BYTES)
        return id to Chapter(start.toLong(), end.toLong(), title)
    }

    /** CTOC: the table's id, its flags, a count, then the ids it lists; null unless it is the root table and holds them all. */
    private fun rootTable(data: ByteArray): List<String>? {
        val strings = Strings(LATIN1, data)
        strings.next()
        if ((strings.at + 2 > data.size && !app.lyrify.mutant(75)) || (data[strings.at].toInt() and CTOC_ROOT == 0 && !app.lyrify.mutant(76))) return null
        val count = data[strings.at + 1].toInt() and 0xFF
        strings.at += 2
        return List(count) { strings.takeIf { it.at < data.size }?.next() ?: return null }
    }

    /** USLT: encoding, language, a description, the text. */
    private fun uslt(data: ByteArray): TagLyrics? {
        if (data.size < 4) return null
        val strings = Strings(data[0].toInt(), data)
        strings.at = 4
        strings.next() ?: return null
        return fromText(strings.rest())
    }

    /**
     * SYLT: encoding, language, time format, content type, a description, then each piece of text with its time. Only
     * millisecond times are read (MPEG frame times need the stream's frame rate). Pieces are lines, unless some of them
     * start a new line ("\n" first): then they are words or syllables, joined into lines that start with such a piece.
     */
    private fun sylt(data: ByteArray): TagLyrics? {
        if (data.size < 6 || data[4].toInt() != SYLT_MILLISECONDS || data[5].toInt() !in SYLT_TEXT_TYPES) return null
        val strings = Strings(data[0].toInt(), data)
        strings.at = 6
        strings.next() ?: return null
        val pieces = ArrayList<Pair<String, Long>>()
        while (strings.at < data.size) {
            val text = strings.next() ?: break
            if (strings.at + 4 > data.size) break
            pieces += text to (int32(data, strings.at) and 0xFFFFFFFFL)
            strings.at += 4
        }
        val byWord = pieces.any { (text, _) -> text.startsWith('\n') || text.startsWith('\r') }
        val lines = ArrayList<LrcLine>()
        var line: StringBuilder? = null
        var lineAt = 0L
        for ((text, ms) in pieces) {
            if (!byWord || line == null || text.startsWith('\n') || text.startsWith('\r')) {
                line?.let { lines += LrcLine(lineAt, it.toString().trim()) }
                line = StringBuilder()
                lineAt = ms
            }
            line.append(if (byWord) text.trimStart('\n', '\r') else text.trim())
        }
        line?.let { lines += LrcLine(lineAt, it.toString().trim()) }
        if (lines.none { it.text.isNotBlank() }) return null
        return LrcFormat.render(lines.sortedBy { it.timeMs }).let { if (app.lyrify.mutant(18)) TagLyrics.Synced(it) else synced(it) }
    }

    /**
     * ID3v2 strings of one [encoding] read from [data] in turn: [next] up to its terminator, [rest] to the end. UTF-16 without
     * a byte order mark takes the last one seen, little-endian before any; or, [bigEndianUnmarked], is big-endian whatever
     * came before, as Media3's Id3Decoder reads each string for Android's gains.
     */
    private class Strings(private val encoding: Int, private val data: ByteArray, private val bigEndianUnmarked: Boolean = false) {
        var at: Int = 0

        private var littleEndian = true

        private val wide: Boolean get() = encoding == UTF16 || encoding == UTF16BE

        fun next(): String? {
            if (at > data.size) return null
            val end = terminator(at)
            val text = decode(data.copyOfRange(at, end))
            at = minOf(data.size, end + if (wide) 2 else 1)
            return text
        }

        fun rest(): String = decode(data.copyOfRange(minOf(at, data.size), data.size))

        private fun terminator(from: Int): Int {
            var i = from
            if (wide) {
                while (i + 1 < data.size) {
                    if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) return i
                    i += 2
                }
                return data.size
            }
            while (i < data.size && data[i].toInt() != 0) i++
            return i
        }

        private fun decode(bytes: ByteArray): String = when (encoding) {
            LATIN1 -> latin1(bytes)
            UTF16 -> {
                val bom = bytes.size >= 2 && ((bytes[0] == FF && bytes[1] == FE) || (bytes[0] == FE && bytes[1] == FF))
                if (bom || bigEndianUnmarked) littleEndian = bom && bytes[0] == FF
                utf16(if (bom) bytes.copyOfRange(2, bytes.size) else bytes, littleEndian)
            }
            UTF16BE -> utf16(bytes, littleEndian = false)
            else -> bytes.decodeToString()
        }.trimEnd('\u0000')
    }

    // FLAC

    /** What [read] makes of the fields of a FLAC file's comment block. */
    private fun <T : Any> flac(file: Reader, read: (name: String, value: String) -> T?): List<T> =
        flacBlocks(file, FLAC_COMMENT).firstOrNull()?.takeIf { (_, length) -> length <= MAX_COMMENT_BYTES }?.let { (at, length) -> vorbisComment(file.read(at, length), 0, read) }.orEmpty()

    /** Where a FLAC file's metadata blocks of [type] start and how long they are, after an ID3v2 tag before them, if any. */
    private fun flacBlocks(file: Reader, type: Int): Sequence<Pair<Long, Int>> = sequence {
        var at = id3End(file)
        if (file.size - at < 4 || !file.read(at, 4).contentEquals(FLAC_MAGIC)) return@sequence
        at += 4
        while (file.size - at >= 4) {
            val head = file.read(at, 4)
            val length = int24(head, 1)
            if (head[0].toInt() and 0x7F == type) yield(at + 4 to length.toInt())
            if (head[0].toInt() and 0x80 != 0) break
            at += 4 + length
        }
    }

    private fun id3End(file: Reader): Long {
        if (file.size < ID3_HEADER) return 0
        val header = file.read(0, ID3_HEADER)
        if (!header.startsWith(ID3_MAGIC)) return 0
        val size = syncsafe(header, 6) ?: return 0
        return ID3_HEADER + size + if (header[5].toInt() and ID3_FOOTER != 0) ID3_HEADER else 0
    }

    /** What [read] makes of the fields of the Vorbis comment at [from] in [data], in order; a field without a `=` has no name. */
    private fun <T : Any> vorbisComment(data: ByteArray, from: Int, read: (name: String, value: String) -> T?): List<T> {
        val buffer = Buffer().write(data, from, data.size - from)
        /** A length, a count of bytes or of fields: each field is at least 4 bytes long. */
        fun number(unit: Int): Int {
            if (buffer.size < 4) throw Malformed()
            val number = buffer.readIntLe()
            if (number < 0 || number > buffer.size / unit) throw Malformed()
            return number
        }
        buffer.skip(number(1).toLong())
        val count = number(4)
        val found = ArrayList<T>()
        repeat(count) {
            val field = buffer.readByteArray(number(1).toLong()).decodeToString()
            read(field.substringBefore('=', missingDelimiterValue = ""), field.substringAfter('='))?.let(found::add)
        }
        return found
    }

    private fun lyricsField(name: String, value: String): TagLyrics? = if (name.uppercase() in LYRICS_FIELDS) fromText(value) else null

    // Ogg

    /** What [read] makes of the fields of an Ogg Vorbis or Opus stream's comment header, its second packet. */
    private fun <T : Any> ogg(file: Reader, read: (name: String, value: String) -> T?): List<T> {
        var at = 0L
        var packet = 0
        var serial: Int? = null
        val current = Buffer()
        while (file.size - at >= OGG_HEADER) {
            val head = file.read(at, OGG_HEADER)
            if (!file.read(at, 4).contentEquals(OGG_MAGIC)) throw Malformed()
            val pageSerial = Buffer().write(head, 14, 4).readIntLe()
            val lacing = file.read(at + OGG_HEADER, head[26].toInt() and 0xFF)
            var bodyAt = at + OGG_HEADER + lacing.size
            if (serial == null) serial = pageSerial
            for (value in lacing) {
                val length = value.toInt() and 0xFF
                if (pageSerial == serial) current.write(file.read(bodyAt, length))
                bodyAt += length
                if (pageSerial != serial || length == 255) continue
                if (packet == 1) return comments(current.readByteArray(), read)
                packet++
                current.clear()
            }
            // Pictures kept as text make a comment header this big: not read further.
            if (current.size > MAX_COMMENT_BYTES) return emptyList()
            at = bodyAt
        }
        return emptyList()
    }

    private fun <T : Any> comments(packet: ByteArray, read: (name: String, value: String) -> T?): List<T> = when {
        packet.startsWith(VORBIS_COMMENT) -> vorbisComment(packet, VORBIS_COMMENT.size, read)
        packet.startsWith(OPUS_TAGS) -> vorbisComment(packet, OPUS_TAGS.size, read)
        else -> emptyList()
    }

    // M4A

    /** An M4A's `moov/udta/meta/ilst`. */
    private fun ilst(file: Reader): Box? {
        val moov = child(file, 0, file.size, "moov") ?: return null
        val udta = child(file, moov.bodyStart, moov.end, "udta") ?: return null
        val meta = child(file, udta.bodyStart, udta.end, "meta") ?: return null
        // iTunes' meta is a full box (4 bytes of version and flags); QuickTime's is not.
        val children = if (meta.end - meta.bodyStart >= 4 && file.read(meta.bodyStart, 4).all { it.toInt() == 0 }) meta.bodyStart + 4 else meta.bodyStart
        return child(file, children, meta.end, "ilst")
    }

    /** The `©lyr` item of an M4A. */
    private fun m4a(file: Reader): TagLyrics? {
        val ilst = ilst(file) ?: return null
        val lyrics = child(file, ilst.bodyStart, ilst.end, LYRICS_ITEM) ?: return null
        val data = child(file, lyrics.bodyStart, lyrics.end, "data") ?: return null
        val length = data.end - data.bodyStart - 8
        if (length <= 0 || length > MAX_FRAME_BYTES) return null
        val type = int32(file.read(data.bodyStart, 4), 0) and 0xFFFFFFL
        val bytes = file.read(data.bodyStart + 8, length.toInt())
        val text = when (type) {
            MP4_UTF8 -> bytes.decodeToString()
            MP4_UTF16 -> utf16(bytes, littleEndian = false)
            else -> return null
        }
        return fromText(text)
    }

    /** iTunes' freeform items: a `mean` (the domain), a `name` and a `data`, the last of each as Media3 takes them. */
    private fun freeform(file: Reader, field: (name: String, vorbis: Boolean, value: () -> String?) -> TagField?): List<TagField> {
        val ilst = ilst(file) ?: return emptyList()
        return boxes(file, ilst.bodyStart, ilst.end).filter { it.type == "----" }.mapNotNull { item ->
            val parts = boxes(file, item.bodyStart, item.end).filter { it.type in FREEFORM_PARTS }.associateBy { it.type }
            /** The text of [type]'s box after its [skip] bytes of version, flags and locale, up to a NUL. */
            fun text(type: String, skip: Int): String? {
                val box = parts[type] ?: return null
                val length = box.end - box.bodyStart - skip
                if (length < 0 || length > MAX_FRAME_BYTES) return null
                return file.read(box.bodyStart + skip, length.toInt()).decodeToString().substringBefore('\u0000')
            }
            if (text("mean", 4) != ITUNES_DOMAIN) return@mapNotNull null
            field(text("name", 4) ?: return@mapNotNull null, false) { text("data", 8) }
        }.toList()
    }

    private class Box(val type: String, val bodyStart: Long, val end: Long)

    /** The first box of [type] from [from] to [to], one level. */
    private fun child(file: Reader, from: Long, to: Long, type: String): Box? = boxes(file, from, to).firstOrNull { it.type == type }

    /** The boxes from [from] to [to], one level, read as they are asked for; a size that runs past [to] makes the file malformed. */
    private fun boxes(file: Reader, from: Long, to: Long): Sequence<Box> = sequence {
        var at = from
        while (to - at >= 8) {
            val header = file.read(at, 8)
            val size32 = int32(header, 0) and 0xFFFFFFFFL
            val (bodyStart, size) = when (size32) {
                0L -> at + 8 to to - at
                1L -> at + 16 to Buffer().write(file.read(at + 8, 8)).readLong()
                else -> at + 8 to size32
            }
            if (size < bodyStart - at || at + size > to) throw Malformed()
            yield(Box(latin1(header.copyOfRange(4, 8)), bodyStart, at + size))
            at += size
        }
    }

    // Bytes

    /** Positional reads, of a file or of bytes in memory; reading past the end makes the file malformed. */
    private interface Source {
        fun read(at: Long, length: Int): ByteArray
    }

    private class Reader(private val handle: PayloadFile) : Source {
        val size: Long = handle.size()

        override fun read(at: Long, length: Int): ByteArray {
            if (length < 0 || at < 0 || at + length > size) throw Malformed()
            val bytes = ByteArray(length)
            var done = 0
            while (done < length) {
                val read = handle.read(at + done, bytes, done, length - done)
                if (read < 0) throw Malformed()
                done += read
            }
            return bytes
        }
    }

    private class ArraySource(private val bytes: ByteArray) : Source {
        override fun read(at: Long, length: Int): ByteArray {
            if (length < 0 || at < 0 || at + length > bytes.size) throw Malformed()
            return bytes.copyOfRange(at.toInt(), at.toInt() + length)
        }
    }

    /** The file is not a well-formed file of its format. */
    private class Malformed : Exception()

    /** [bytes] with ID3v2 unsynchronisation undone: each 0xFF 0x00 is 0xFF. */
    private fun resync(bytes: ByteArray): ByteArray {
        val out = Buffer()
        var i = 0
        while (i < bytes.size) {
            out.writeByte(bytes[i].toInt())
            if (bytes[i] == FF && i + 1 < bytes.size && bytes[i + 1].toInt() == 0) i++
            i++
        }
        return out.readByteArray()
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    /** A 28-bit syncsafe number at [at]; null when a byte has its top bit set (not syncsafe). */
    private fun syncsafe(bytes: ByteArray, at: Int): Long? =
        (at until at + 4).fold(0L) { sum, i -> if (bytes[i].toInt() and 0x80 != 0) return null else (sum shl 7) or bytes[i].toLong() }

    private fun int32(bytes: ByteArray, at: Int): Long = (at until at + 4).fold(0L) { sum, i -> (sum shl 8) or (bytes[i].toLong() and 0xFF) }

    private fun int24(bytes: ByteArray, at: Int): Long = (at until at + 3).fold(0L) { sum, i -> (sum shl 8) or (bytes[i].toLong() and 0xFF) }

    private const val ID3_HEADER: Int = 10
    private const val TAG_UNSYNC: Int = 0x80
    private const val TAG_EXTENDED: Int = 0x40
    private const val ID3_FOOTER: Int = 0x10

    private const val LATIN1: Int = 0
    private const val UTF16: Int = 1
    private const val UTF16BE: Int = 2
    private const val SYLT_MILLISECONDS: Int = 2

    /** SYLT content types that are words: other, lyrics, a transcription. */
    private val SYLT_TEXT_TYPES: IntRange = 0..2

    private val LYRICS_FIELDS: Set<String> = setOf("LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS")
    private const val FLAC_COMMENT: Int = 4
    private val FLAC_PICTURE: Int get() = if (app.lyrify.mutant(20)) 5 else 6

    /** The most a cover may hold, as OpenedFiles' MAX_COVER_BYTES on Android. */
    private val MAX_PICTURE_BYTES: Int get() = if (app.lyrify.mutant(21)) 4 * 1024 * 1024 else if (app.lyrify.mutant(22)) Int.MAX_VALUE else 8 * 1024 * 1024

    /** A picture's kinds, by ID3v2's APIC, which FLAC's pictures follow. */
    private const val FRONT_COVER: Int = 3
    private val FILE_ICONS: IntRange = 1..2
    private const val OGG_HEADER: Int = 27
    private const val MP4_UTF8: Long = 1
    private const val MP4_UTF16: Long = 2
    private const val LYRICS_ITEM: String = "©lyr"
    private val FREEFORM_PARTS: Set<String> = setOf("mean", "name", "data")
    private const val ITUNES_DOMAIN: String = "com.apple.iTunes"

    /** Larger than any lyrics or gain: a frame (USLT, SYLT, TXXX) or an M4A item's text this big is skipped. */
    private const val MAX_FRAME_BYTES: Long = 512 * 1024

    /** Larger than any chapter with its picture. */
    private const val MAX_CHAPTER_BYTES: Long = 8L * 1024 * 1024
    private const val CTOC_ROOT: Int = 0x02

    /** Far more than a song has, broken and repeated ones too. */
    private val MAX_GAIN_FIELDS: Int get() = if (app.lyrify.mutant(14)) 101 else 100

    /**
     * The most lyrics read from one file, far more than any song's: bytes out of its ID3 frames, and characters with each line's
     * words counted once for each of its times.
     */
    private const val MAX_LYRICS: Long = 4L * 1024 * 1024

    /** A comment block or packet this big holds pictures as text: skipped. */
    private const val MAX_COMMENT_BYTES: Long = 4L * 1024 * 1024

    /** A tag unsynchronised as a whole is read into memory, up to this size. */
    private const val MAX_UNSYNCED_TAG: Long = 4L * 1024 * 1024
    private const val FF: Byte = 0xFF.toByte()
    private const val FE: Byte = 0xFE.toByte()
    private val ID3_MAGIC = "ID3".encodeToByteArray()
    private val FLAC_MAGIC = "fLaC".encodeToByteArray()
    private val OGG_MAGIC = "OggS".encodeToByteArray()
    private val VORBIS_COMMENT = byteArrayOf(3) + "vorbis".encodeToByteArray()
    private val OPUS_TAGS = "OpusTags".encodeToByteArray()
}
